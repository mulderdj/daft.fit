package fit.daft.ui.maps

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fit.daft.ui.charts.ChartCursorState
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons

/** Saves a map style picked on a map (DaftApp sets it to Settings > Appearance); null = picker hidden. */
val LocalMapBasemapChange = staticCompositionLocalOf<((MapBasemapSettings) -> Unit)?> { null }

/**
 * The activity's Route map as in the Capacitor app: the trace coloured by a metric, the metric and
 * map style pickers and Full screen over its top right, the colour scale at its bottom left.
 * Full screen adds +, − and Fit and the height and metric along the distance at the foot.
 */
@Composable
fun RouteMapPanel(
    track: RouteTrack,
    style: RouteMapStyle,
    modifier: Modifier = Modifier,
    cursorState: ChartCursorState? = null,
    segmentHandles: SegmentHandleState? = null,
    preferNativeMap: Boolean = true,
    initialMetric: RouteMetric? = null,
    onMetricChange: (RouteMetric) -> Unit = {},
) {
    var choice by rememberSaveable { mutableStateOf(initialMetric?.id) }
    val metric = track.resolve(RouteMetric.of(choice))
    val setMetric: (RouteMetric) -> Unit = { choice = it.id; onMetricChange(it) }
    var full by rememberSaveable { mutableStateOf(false) }
    val points = remember(track, metric) { track.colored(metric) }
    val cursor = rememberTrackCursor(track, cursorState)
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    Box(modifier.clip(shape)) {
        RouteMap(
            points = points,
            style = style,
            modifier = Modifier.fillMaxSize(),
            strokeColor = DaftThemeTokens.colors.accent,
            cursorState = cursor,
            segmentHandles = segmentHandles,
            preferNativeMap = preferNativeMap,
        )
        MapToolbar(track, metric, setMetric, Modifier.align(Alignment.TopEnd).padding(4.dp)) {
            IconButton(onClick = { full = true }) {
                Icon(DaftIcons.Fullscreen, contentDescription = daftString("layout.fullScreen"), tint = DaftThemeTokens.colors.ink)
            }
        }
        MetricLegend(track, metric, Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 28.dp))
    }
    if (full) {
        RouteMapFullScreen(track, style, metric, setMetric, preferNativeMap) { full = false }
    }
}

@Composable
private fun MapToolbar(
    track: RouteTrack,
    metric: RouteMetric,
    onMetric: (RouteMetric) -> Unit,
    modifier: Modifier,
    trailing: @Composable () -> Unit,
) {
    val basemap = LocalMapBasemap.current
    val change = LocalMapBasemapChange.current
    val metricNames = RouteMetric.entries.associateWith { daftString(it.labelKey) }
    val styleNames = MapStyleId.entries.associateWith { s ->
        when (s) {
            MapStyleId.STANDARD -> daftString("rmap.standard")
            MapStyleId.VECTOR -> daftString("rmap.vector")
            MapStyleId.TERRAIN -> daftString("rmap.terrain")
            MapStyleId.SATELLITE -> daftString("rmap.satellite")
            MapStyleId.CUSTOM -> daftString("rmap.custom")
            else -> s.label
        }
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (track.availableMetrics.size > 1) {
            DaftChipSelect(
                options = track.availableMetrics,
                selected = metric,
                onSelect = onMetric,
                labelOf = { metricNames.getValue(it) },
                contentDescription = daftString("rmap.colour"),
            )
        }
        if (change != null) {
            DaftChipSelect(
                options = MapStyleId.entries,
                selected = basemap.style,
                onSelect = { change(basemap.copy(style = it)) },
                labelOf = { styleNames.getValue(it) },
                contentDescription = daftString("rmap.style"),
            )
        }
        trailing()
    }
}

/** The colour scale under the trace: power zones with an FTP, else the metric's ramp, low to high. */
@Composable
fun MetricLegend(track: RouteTrack, metric: RouteMetric, modifier: Modifier = Modifier) {
    val range = track.range(metric) ?: return
    val colors = DaftThemeTokens.colors
    val ramp: List<Color> = when {
        metric == RouteMetric.POWER && (track.ftp ?: 0.0) > 0 -> RouteRamps.ZONES.map { Color(it) }
        metric == RouteMetric.GRADE -> RouteRamps.GRADE.map { Color(it) }
        metric == RouteMetric.ELEVATION -> RouteRamps.ELEVATION.map { Color(it) }
        else -> RouteRamps.HEAT.map { Color(it) }
    }
    val unit = if (metric.unit.isNotEmpty() && metric != RouteMetric.GRADE) " ${metric.unit}" else ""
    val style = TextStyle(fontSize = 12.sp, color = colors.ink)
    Row(
        modifier
            .background(colors.surface.copy(alpha = 0.85f), RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp)
            .semantics { contentDescription = "${metric.format(range.min)} – ${metric.format(range.max)}$unit" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(metric.format(range.min), style = style)
        Box(Modifier.width(72.dp).height(6.dp).clip(RoundedCornerShape(3.dp)).background(Brush.horizontalGradient(ramp)))
        Text(metric.format(range.max) + unit, style = style)
    }
}

/** Full screen: the map with +, − and Fit, the pickers and Close, and the profile along the foot. */
@Composable
fun RouteMapFullScreen(
    track: RouteTrack,
    style: RouteMapStyle,
    metric: RouteMetric,
    onMetric: (RouteMetric) -> Unit,
    preferNativeMap: Boolean,
    onClose: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val controls = remember { RouteMapControls() }
    val cursor = remember { ChartCursorState() }
    val points = remember(track, metric) { track.colored(metric) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(colors.bg)) {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                RouteMap(
                    points = points,
                    style = style,
                    modifier = Modifier.fillMaxSize(),
                    strokeColor = colors.accent,
                    cursorState = cursor,
                    preferNativeMap = preferNativeMap,
                    controls = controls,
                )
                MapToolbar(track, metric, onMetric, Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                    IconButton(onClick = onClose) {
                        Icon(DaftIcons.Close, contentDescription = daftString("rc.closeFull"), tint = colors.ink)
                    }
                }
                ZoomButtons(controls, Modifier.align(Alignment.BottomEnd).padding(8.dp))
                MetricLegend(track, metric, Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 28.dp))
            }
            RouteProfileChart(
                track = track,
                metric = metric,
                modifier = Modifier.fillMaxWidth().height(170.dp).background(colors.surface),
                onPick = { i -> if (i == null) cursor.clear() else cursor.setFromFraction(i.toFloat() / maxOf(1, track.points.size - 1), track.points.size) },
            )
        }
    }
}

@Composable
private fun ZoomButtons(controls: RouteMapControls, modifier: Modifier) {
    val colors = DaftThemeTokens.colors
    val box = Modifier.background(colors.surface2, RoundedCornerShape(6.dp))
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.End) {
        IconButton(onClick = controls::zoomIn, modifier = box.size(36.dp)) {
            Icon(DaftIcons.Add, contentDescription = daftString("rmap.zoomIn"), tint = colors.ink, modifier = Modifier.size(18.dp))
        }
        IconButton(onClick = controls::zoomOut, modifier = box.size(36.dp)) {
            Icon(DaftIcons.Remove, contentDescription = daftString("rmap.zoomOut"), tint = colors.ink, modifier = Modifier.size(18.dp))
        }
        val fitLabel = daftString("rmap.fitRoute")
        Box(
            box.size(36.dp).clickable(role = Role.Button, onClick = controls::fit).semantics { contentDescription = fitLabel },
            contentAlignment = Alignment.Center,
        ) { Text(daftString("rmap.fit"), fontSize = 12.sp, color = colors.ink) }
    }
}

/** The external cursor (an activity chart's sample index) as an index into the track's points. */
@Composable
private fun rememberTrackCursor(track: RouteTrack, external: ChartCursorState?): ChartCursorState {
    val local = remember(track) { ChartCursorState() }
    LaunchedEffect(track, external) {
        if (external == null) return@LaunchedEffect
        snapshotFlow { external.activeIndex }.collect { sample ->
            if (sample == null) {
                local.clear()
            } else {
                val pts = track.points
                var lo = 0; var hi = pts.size - 1
                while (lo < hi) {
                    val mid = (lo + hi) ushr 1
                    if (pts[mid].sampleIndex < sample) lo = mid + 1 else hi = mid
                }
                local.setFromFraction(lo.toFloat() / maxOf(1, pts.size - 1), pts.size)
            }
        }
    }
    return local
}

/**
 * The chart along the foot of the full-screen map (map-chart.js): the height profile filled in grey
 * on its own scale (left), the metric the trace is coloured by as a line on its scale (right),
 * the distance along the foot. A finger or the mouse on it puts the marker on the map.
 */
@Composable
fun RouteProfileChart(
    track: RouteTrack,
    metric: RouteMetric,
    modifier: Modifier = Modifier,
    onPick: (Int?) -> Unit = {},
) {
    val colors = DaftThemeTokens.colors
    val measurer = rememberTextMeasurer()
    val alt = remember(track) { track.values(RouteMetric.ELEVATION) }
    val met = remember(track, metric) { if (metric == RouteMetric.NONE || metric == RouteMetric.ELEVATION) null else track.values(metric) }
    var at by remember(track) { mutableStateOf<Int?>(null) }
    val label = daftString("rmap.chart")
    val title = if (metric == RouteMetric.NONE) "" else daftString(metric.labelKey)
    val metricColor = when (metric) {
        RouteMetric.HEART_RATE -> Color(0xFFE5484D)
        RouteMetric.CADENCE -> Color(0xFFB38CFF)
        RouteMetric.SPEED -> DaftThemeTokens.zones.zone2
        RouteMetric.GRADE -> colors.warn
        else -> colors.accent
    }
    fun pick(x: Float, w: Float, pad: Float) {
        val frac = ((x - pad) / (w - 2 * pad)).coerceIn(0f, 1f)
        val i = track.indexAt(frac * track.totalM)
        at = i; onPick(i)
    }
    Canvas(
        modifier
            .semantics { contentDescription = label }
            .pointerInput(track) { detectTapGestures { pick(it.x, size.width.toFloat(), PAD.toPx()) } }
            .pointerInput(track) {
                detectDragGestures(
                    onDragStart = { pick(it.x, size.width.toFloat(), PAD.toPx()) },
                    onDragEnd = { },
                ) { change, _ -> pick(change.position.x, size.width.toFloat(), PAD.toPx()) }
            },
    ) {
        drawProfile(track, alt, met, metric, title, metricColor, colors.muted, colors.ink, at, measurer)
    }
}

private val PAD = 40.dp

private fun DrawScope.drawProfile(
    track: RouteTrack,
    alt: List<Double?>,
    met: List<Double?>?,
    metric: RouteMetric,
    title: String,
    metricColor: Color,
    muted: Color,
    ink: Color,
    at: Int?,
    measurer: TextMeasurer,
) {
    val n = track.points.size
    if (n < 2) return
    val l = PAD.toPx(); val r = PAD.toPx()
    val t = 26.dp.toPx(); val b = 22.dp.toPx()
    val w = size.width; val h = size.height
    val d0 = track.distance.first(); val d1 = track.distance.last()
    fun x(i: Int) = l + ((track.distance[i] - d0) / maxOf(1.0, d1 - d0)).toFloat() * (w - l - r)
    fun scale(vs: List<Double?>, minSpan: Double): ((Double) -> Float)? {
        val nums = vs.filterNotNull()
        if (nums.isEmpty()) return null
        val lo = nums.min(); val hi = nums.max()
        val mid = (lo + hi) / 2; val half = maxOf(hi - lo, minSpan) / 2
        return { v -> (t + (1 - (v - (mid - half)) / (2 * half)) * (h - t - b)).toFloat() }
    }
    val small = TextStyle(fontSize = 12.sp, color = muted)
    fun text(s: String, x: Float, y: Float, alignRight: Boolean = false, style: TextStyle = small) {
        val m = measurer.measure(s, style)
        drawText(m, topLeft = Offset(if (alignRight) x - m.size.width else x, y - m.size.height / 2f))
    }
    if (title.isNotEmpty()) {
        val m = measurer.measure(title, TextStyle(fontSize = 13.sp, color = ink))
        drawText(m, topLeft = Offset((w - m.size.width) / 2f, 4.dp.toPx()))
    }
    // the height profile, filled from the foot, on its own scale (left)
    scale(alt, 20.0)?.let { y ->
        val path = Path(); val line = Path()
        var first = -1; var last = -1
        for (i in 0 until n) {
            val v = alt[i] ?: continue
            if (first < 0) { first = i; path.moveTo(x(i), h - b); path.lineTo(x(i), y(v)); line.moveTo(x(i), y(v)) } else { path.lineTo(x(i), y(v)); line.lineTo(x(i), y(v)) }
            last = i
        }
        if (first >= 0) {
            path.lineTo(x(last), h - b); path.close()
            drawPath(path, muted.copy(alpha = 0.2f))
            drawPath(line, muted, style = Stroke(1f))
            val nums = alt.filterNotNull()
            text("${nums.max().toInt()} m", l - 6.dp.toPx(), t + 4.dp.toPx(), alignRight = true)
            text("${nums.min().toInt()} m", l - 6.dp.toPx(), h - b - 4.dp.toPx(), alignRight = true)
        }
    }
    // the metric the trace is coloured by, on its own scale (right)
    if (met != null) scale(met, 1.0)?.let { y ->
        val line = Path(); var pen = false
        for (i in 0 until n) {
            val v = met[i]
            if (v == null) { pen = false; continue }
            if (pen) line.lineTo(x(i), y(v)) else line.moveTo(x(i), y(v))
            pen = true
        }
        drawPath(line, metricColor, style = Stroke(1.5.dp.toPx()))
        val nums = met.filterNotNull()
        text(metric.format(nums.max()), w - r + 6.dp.toPx(), t + 4.dp.toPx())
        text(metric.format(nums.min()), w - r + 6.dp.toPx(), h - b - 4.dp.toPx())
    }
    // the distance along the foot
    text("0", l, h - b / 2)
    val km = (d1 - d0) / 1000.0
    val kmText = if (d1 - d0 < 10_000) "${(km * 100).toInt() / 100.0} km" else "${(km * 10).toInt() / 10.0} km"
    text(kmText, w - r, h - b / 2, alignRight = true)
    // where the finger is
    if (at != null && at in 0 until n) {
        val px = x(at)
        drawLine(ink, Offset(px, t), Offset(px, h - b), strokeWidth = 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f)))
        val parts = buildList {
            add(kmLabel(track.distance[at] - d0))
            alt[at]?.let { add("${it.toInt()} m") }
            met?.get(at)?.let { add(metric.format(it) + if (metric.unit.isNotEmpty() && metric != RouteMetric.GRADE) " ${metric.unit}" else "") }
        }
        val m = measurer.measure(parts.joinToString(" · "), TextStyle(fontSize = 12.sp, color = ink))
        val tx = (px - m.size.width / 2f).coerceIn(0f, w - m.size.width)
        drawText(m, topLeft = Offset(tx, t - m.size.height - 1f))
    }
}

private fun kmLabel(m: Double): String = "${(m / 100.0).toInt() / 10.0} km"
