package fit.daft.ui.maps

import fit.daft.ui.designsystem.dismissOnEscape
import fit.daft.ui.designsystem.DaftFullScreen
import fit.daft.ui.designsystem.DaftFilterChips
import androidx.compose.ui.semantics.role
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fit.daft.ui.charts.ChartCursorState
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftUnits
import fit.daft.ui.designsystem.LocalDaftUnits
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons

/** Saves a map style picked on a map (DaftApp sets it to Settings > Appearance); null = picker hidden. */
val LocalMapBasemapChange = staticCompositionLocalOf<((MapBasemapSettings) -> Unit)?> { null }

/**
 * The activity's Route map as in the Capacitor app: the trace coloured by a metric, the metric and
 * map style pickers and Full screen over its top right, the colour scale at its bottom left.
 * The map stays still on the page; full screen can be panned and zoomed, with +, − and Fit, and has
 * the heights and the chosen series along the distance at the foot.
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
    // The chart's own series, by id; null = heights and what the trace is coloured by.
    var series by rememberSaveable { mutableStateOf<String?>(null) }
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
            interactive = false,
        )
        // Android's map view keeps a touch to itself even with its gestures off, so this takes it instead and
        // leaves it to the page. The corner with the map's credits button stays free.
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().weight(1f).pointerInput(Unit) { })
            Box(Modifier.fillMaxWidth().height(48.dp).padding(end = 48.dp).pointerInput(Unit) { })
        }
        MapToolbar(track, metric, setMetric, Modifier.align(Alignment.TopEnd).padding(4.dp)) {
            IconButton(onClick = { full = true }) {
                Icon(DaftIcons.Fullscreen, contentDescription = daftString("layout.fullScreen"), tint = DaftThemeTokens.colors.ink)
            }
        }
        MetricLegend(track, metric, Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 28.dp))
    }
    if (full) {
        RouteMapFullScreen(
            track, style, metric, setMetric, preferNativeMap,
            series = series?.split(",")?.mapNotNull(RouteMetric::of)?.toSet() ?: setOf(RouteMetric.ELEVATION, metric),
            onSeries = { s -> series = s.joinToString(",") { it.id } },
        ) { full = false }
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
    val units = LocalDaftUnits.current
    val unit = metric.suffix(units)
    // the cold end first: for a pace that is the slowest
    val (low, high) = (range.min to range.max).let { (a, b) -> if (metric == RouteMetric.PACE) b to a else a to b }
    val style = TextStyle(fontSize = 12.sp, color = colors.ink)
    Row(
        modifier
            .background(colors.surface.copy(alpha = 0.85f), RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp)
            .semantics { contentDescription = "${metric.format(low, units)} – ${metric.format(high, units)}$unit" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(metric.format(low, units), style = style)
        Box(Modifier.width(72.dp).height(6.dp).clip(RoundedCornerShape(3.dp)).background(Brush.horizontalGradient(ramp)))
        Text(metric.format(high, units) + unit, style = style)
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
    series: Set<RouteMetric>,
    onSeries: (Set<RouteMetric>) -> Unit,
    onClose: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val controls = remember { RouteMapControls() }
    val cursor = remember { ChartCursorState() }
    val points = remember(track, metric) { track.colored(metric) }
    // The map goes on behind the system bars; what is on it, and the chart, stay clear of them.
    val clear = WindowInsets.safeDrawing
    DaftFullScreen(onClose) {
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
                MapToolbar(track, metric, onMetric, Modifier.align(Alignment.TopEnd).windowInsetsPadding(clear.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(4.dp)) {
                    IconButton(onClick = onClose) {
                        Icon(DaftIcons.Close, contentDescription = daftString("rc.closeFull"), tint = colors.ink)
                    }
                }
                ZoomButtons(controls, Modifier.align(Alignment.BottomEnd).windowInsetsPadding(clear.only(WindowInsetsSides.Horizontal)).padding(8.dp))
                MetricLegend(track, metric, Modifier.align(Alignment.BottomStart).windowInsetsPadding(clear.only(WindowInsetsSides.Horizontal)).padding(start = 8.dp, bottom = 28.dp))
            }
            RouteProfileChart(
                track = track,
                shown = series,
                onShown = onSeries,
                modifier = Modifier.fillMaxWidth().background(colors.surface).windowInsetsPadding(clear.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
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

/** The colour of a series on the chart, as on the activity's own chart. */
@Composable
private fun seriesColor(metric: RouteMetric): Color {
    val colors = DaftThemeTokens.colors
    return when (metric) {
        RouteMetric.HEART_RATE -> Color(0xFFE5484D)
        RouteMetric.CADENCE, RouteMetric.STEPS -> Color(0xFFB38CFF)
        RouteMetric.SPEED, RouteMetric.PACE -> DaftThemeTokens.zones.zone2
        RouteMetric.GRADE -> colors.warn
        RouteMetric.ELEVATION -> colors.muted
        else -> colors.accent
    }
}

/**
 * The chart along the foot of the full-screen map (map-chart.js): the height profile filled in grey
 * on its own scale (left), the other series [shown] as lines, each on its own scale (the first one's
 * on the right), the distance along the foot. The menu above it picks the series; beside it their
 * names, or their values where the finger is. A finger or the mouse on it puts the marker on the map.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RouteProfileChart(
    track: RouteTrack,
    shown: Set<RouteMetric>,
    modifier: Modifier = Modifier,
    height: Dp = 130.dp,
    /** The menu's choice; null = no menu. */
    onShown: ((Set<RouteMetric>) -> Unit)? = null,
    onPick: (Int?) -> Unit = {},
) {
    val colors = DaftThemeTokens.colors
    val measurer = rememberTextMeasurer()
    val options = remember(track) { track.availableMetrics.filter { it != RouteMetric.NONE } }
    val names = options.associateWith { daftString(it.labelKey) }
    val picked = options.filter { it in shown }
    val values = remember(track, picked) { picked.associateWith(track::values) }
    val lines = picked.filter { it != RouteMetric.ELEVATION }.map { SeriesLine(it, values.getValue(it), seriesColor(it)) }
    val units = LocalDaftUnits.current
    var at by remember(track) { mutableStateOf<Int?>(null) }
    val label = daftString("rmap.chart")
    fun pick(x: Float, w: Float, pad: Float) {
        val frac = ((x - pad) / (w - 2 * pad)).coerceIn(0f, 1f)
        val i = track.indexAt(frac * track.totalM)
        at = i; onPick(i)
    }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().heightIn(min = if (onShown != null) 48.dp else 20.dp).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onShown != null) SeriesPicker(options, names, shown, onShown) else Spacer(Modifier.width(PAD))
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val i = at
                if (i != null) Text(kmLabel(track.distance[i] - track.distance.first()), fontSize = 12.sp, color = colors.ink)
                picked.forEach { m ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.size(7.dp).background(seriesColor(m), CircleShape))
                        val v = i?.let { values.getValue(m)[it] }
                        Text(if (i == null) names.getValue(m) else v?.let { m.format(it, units) + m.suffix(units) } ?: "--", fontSize = 12.sp, color = if (i == null) colors.muted else colors.ink)
                    }
                }
            }
        }
        Canvas(
            Modifier.fillMaxWidth().height(height)
                .semantics { contentDescription = label }
                .pointerInput(track) { detectTapGestures { pick(it.x, size.width.toFloat(), PAD.toPx()) } }
                .pointerInput(track) {
                    detectDragGestures(
                        onDragStart = { pick(it.x, size.width.toFloat(), PAD.toPx()) },
                        onDragEnd = { },
                    ) { change, _ -> pick(change.position.x, size.width.toFloat(), PAD.toPx()) }
                },
        ) {
            drawProfile(track, values[RouteMetric.ELEVATION], lines, colors.muted, colors.ink, at, measurer, units)
        }
    }
}

/** "Series · n/m", as on the activity's own chart. */
@Composable
private fun SeriesPicker(options: List<RouteMetric>, names: Map<RouteMetric, String>, shown: Set<RouteMetric>, onShown: (Set<RouteMetric>) -> Unit) {
    val colors = DaftThemeTokens.colors
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.heightIn(min = 48.dp).semantics { role = Role.DropdownList }) {
            Text(
                daftString("kmp.analysis.series", mapOf("n" to options.count { it in shown }, "total" to options.size)),
                color = colors.ink, style = MaterialTheme.typography.labelMedium,
            )
            Icon(DaftIcons.KeyboardArrowDown, contentDescription = null, tint = colors.muted, modifier = Modifier.size(16.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = colors.surface, modifier = Modifier.dismissOnEscape { open = false }) {
            DaftFilterChips(
                options = options,
                isSelected = { it in shown },
                onToggle = { m -> onShown(options.filter { (it in shown) != (it == m) }.toSet()) },
                labelOf = { names.getValue(it) },
                wrap = true,
                modifier = Modifier.widthIn(max = 320.dp).padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

private class SeriesLine(val metric: RouteMetric, val values: List<Double?>, val color: Color)

private val PAD = 46.dp

private fun DrawScope.drawProfile(
    track: RouteTrack,
    alt: List<Double?>?,
    lines: List<SeriesLine>,
    muted: Color,
    ink: Color,
    at: Int?,
    measurer: TextMeasurer,
    units: DaftUnits,
) {
    val n = track.points.size
    if (n < 2) return
    val left = PAD.toPx(); val r = PAD.toPx()
    val t = 8.dp.toPx(); val b = 22.dp.toPx()
    val w = size.width; val h = size.height
    val d0 = track.distance.first(); val d1 = track.distance.last()
    fun x(i: Int) = left + ((track.distance[i] - d0) / maxOf(1.0, d1 - d0)).toFloat() * (w - left - r)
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
    // the height profile, filled from the foot, on its own scale (left)
    if (alt != null) scale(alt, 20.0)?.let { y ->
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
            text("${nums.max().toInt()} m", left - 6.dp.toPx(), t + 4.dp.toPx(), alignRight = true)
            text("${nums.min().toInt()} m", left - 6.dp.toPx(), h - b - 4.dp.toPx(), alignRight = true)
        }
    }
    // the other series, each on its own scale; the first one's on the right
    lines.forEachIndexed { k, l ->
        // a pace has the faster end up, and steps walked at a stop stay at the foot instead of setting the scale
        val pace = if (l.metric == RouteMetric.PACE) track.range(l.metric) else null
        val vs = if (pace != null) l.values.map { it?.coerceIn(pace.min, pace.max) } else l.values
        val up = scale(vs, if (pace != null) 10.0 else 1.0) ?: return@forEachIndexed
        val y = { v: Double -> if (pace != null) t + (h - b) - up(v) else up(v) }
        val line = Path(); var pen = false
        for (i in 0 until n) {
            val v = vs[i]
            if (v == null) { pen = false; continue }
            if (pen) line.lineTo(x(i), y(v)) else line.moveTo(x(i), y(v))
            pen = true
        }
        drawPath(line, l.color, style = Stroke(1.5.dp.toPx()))
        if (k == 0) {
            val nums = vs.filterNotNull()
            val (top, foot) = if (pace != null) nums.min() to nums.max() else nums.max() to nums.min()
            text(l.metric.format(top, units), w - r + 6.dp.toPx(), t + 4.dp.toPx())
            text(l.metric.format(foot, units), w - r + 6.dp.toPx(), h - b - 4.dp.toPx())
        }
    }
    // the distance along the foot
    text("0", left, h - b / 2)
    val km = (d1 - d0) / 1000.0
    val kmText = if (d1 - d0 < 10_000) "${(km * 100).toInt() / 100.0} km" else "${(km * 10).toInt() / 10.0} km"
    text(kmText, w - r, h - b / 2, alignRight = true)
    // where the finger is
    if (at != null && at in 0 until n) {
        val px = x(at)
        drawLine(ink, Offset(px, t), Offset(px, h - b), strokeWidth = 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f)))
    }
}

private fun kmLabel(m: Double): String = "${(m / 100.0).toInt() / 10.0} km"
