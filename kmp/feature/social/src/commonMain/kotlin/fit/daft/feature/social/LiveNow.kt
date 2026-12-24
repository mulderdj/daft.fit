package fit.daft.feature.social

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fit.daft.protocol.LiveBeacon
import fit.daft.protocol.LivePoint
import fit.daft.protocol.LiveStep
import fit.daft.sync.beacon.LiveHistoryPoint
import fit.daft.sync.beacon.LiveRider
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftUnits
import fit.daft.ui.designsystem.LocalDaftUnits
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import fit.daft.ui.maps.RouteMap
import fit.daft.ui.maps.RouteMapPoint
import fit.daft.ui.maps.RouteMapStyle
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class Hold { OK, NEAR, OFF }

/** How well the rider holds the step's target: within 5 %, within 10 %, or off; null without one. */
internal fun holdOf(p: LivePoint): Hold? {
    val tg = p.step?.target ?: return null
    val (now, want) = listOf(p.power?.toDouble() to tg.power?.toDouble(), p.speed to tg.speed, p.hr?.toDouble() to tg.hr?.toDouble())
        .firstOrNull { it.second != null } ?: return null
    if (now == null || want == null || want == 0.0) return null
    val off = abs(now / want - 1)
    return if (off <= 0.05) Hold.OK else if (off <= 0.10) Hold.NEAR else Hold.OFF
}

internal fun DaftUnits.fmtPace(mps: Double): String {
    if (mps <= 0.0) return "–"
    val s = ofSecPerKm(1000.0 / mps).roundToInt()
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')} $pace"
}

private fun DaftUnits.fmtSpeed(mps: Double, run: Boolean): String {
    if (run) return fmtPace(mps)
    val tenth = (ofMps(mps) * 10).roundToInt()
    return "${tenth / 10}.${tenth % 10} $speed"
}

private fun DaftUnits.targetText(st: LiveStep, run: Boolean): String {
    val tg = st.target
    tg.power?.let { return "$it W" }
    tg.speed?.let { return fmtSpeed(it, run) }
    tg.hr?.let { return "$it bpm" }
    return tg.cadence?.let { "$it ${if (run) "spm" else "rpm"}" }.orEmpty()
}

/**
 * The circle members riding live now, at the top of Feed; nothing while nobody rides. A tap opens a
 * rider wide: the map with the trail, and the last 10 minutes. Ported from `views/live-now.js`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveNow(controller: CirclesController, modifier: Modifier = Modifier, preferNativeMap: Boolean = true) {
    val list by controller.liveRiders.collectAsState()
    if (list.isEmpty()) return
    val colors = DaftThemeTokens.colors
    var open by remember { mutableStateOf<String?>(null) }
    // How fresh a point is changes without a new one.
    val now by produceState(controller.now(), list) {
        while (true) {
            value = controller.now()
            delay(15_000)
        }
    }
    val sorted = controller.reading(list) { list.sortedWith(compareBy({ it.point.status == "ended" }, { nameOf(it.circle, it.rider).lowercase() })) }
    val circles = list.map { it.circle }.distinct().size > 1
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(DaftIcons.Sensors, contentDescription = null, tint = colors.danger, modifier = Modifier.size(18.dp))
            Text(daftString("beacon.liveNow"), style = MaterialTheme.typography.titleMedium, color = colors.ink)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            sorted.forEach { r ->
                val wide = open == r.beacon
                RiderTile(
                    controller, r, now, wide, circles, preferNativeMap,
                    if (wide) Modifier.fillMaxWidth() else Modifier.widthIn(min = 156.dp, max = 320.dp),
                ) { open = if (wide) null else r.beacon }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RiderTile(
    controller: CirclesController,
    b: LiveRider,
    now: Long,
    wide: Boolean,
    circles: Boolean,
    preferNativeMap: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val units = LocalDaftUnits.current
    val p = b.point
    val ended = p.status == "ended"
    val stale = !ended && LiveBeacon.isLiveStale(p, now)
    val run = p.sport == "running"
    val border = when (if (ended) null else holdOf(p)) {
        Hold.OK -> colors.good
        Hold.NEAR -> colors.warn
        Hold.OFF -> colors.danger
        null -> null
    }
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    Column(
        modifier.clip(shape).background(colors.surface).then(if (border != null) Modifier.border(2.dp, border, shape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick).padding(12.dp).alpha(if (stale || ended) 0.6f else 1f),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Text(controller.nameOf(b.circle, b.rider), color = colors.ink, fontWeight = FontWeight.Bold)
            if (circles) Note(controller.circleName(b.circle))
        }
        if (ended) {
            Note(daftString("beacon.finished"))
            return@Column
        }
        p.step?.let { st ->
            val left = st.left?.let { daftString("beacon.left", mapOf("time" to fmtDuration(it.toLong()))) }
            Text(
                listOfNotNull(daftString("beacon.step", mapOf("i" to "${st.i}", "n" to "${st.n}")), left, units.targetText(st, run).ifEmpty { null }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = colors.ink,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            p.power?.let { Big("$it W", p.zones?.power) }
            p.hr?.let { Big("$it bpm", p.zones?.hr) }
        }
        val small = listOfNotNull(
            p.cadence?.let { "$it ${if (run) "spm" else "rpm"}" },
            p.speed?.let { units.fmtSpeed(it, run) },
            p.dist?.let { units.fmtDistance(it.toDouble()) },
            p.climb?.takeIf { it > 0 }?.let { "+${units.fmtHeight(it.toDouble())}" },
            p.elapsed?.let { fmtDuration(it.toLong()) },
        )
        if (small.isNotEmpty()) Note(small.joinToString(" · "))
        when {
            p.status == "hidden" -> Note(daftString("beacon.hiddenHere"))
            p.pos == null && b.trail.isEmpty() -> Note(daftString(if (run) "beacon.indoorRun" else "beacon.indoor"))
        }
        if (stale) {
            val min = ((now - p.t) / 60_000).roundToInt().coerceAtLeast(1)
            Text(daftString("beacon.lastUpdate", mapOf("ago" to daftString("kmp.social.minAgo", mapOf("n" to "$min")))), style = MaterialTheme.typography.bodySmall, color = colors.warn)
        }
        if (!wide) return@Column
        if (b.trail.isNotEmpty()) {
            RouteMap(
                points = b.trail.map { RouteMapPoint(it.lat, it.lon) },
                style = if (colors.bg.red < 0.5f) RouteMapStyle.DARK else RouteMapStyle.LIGHT,
                modifier = Modifier.fillMaxWidth().height(240.dp).clip(shape), strokeColor = colors.accent,
                liveBeaconPosition = p.pos?.let { RouteMapPoint(it.lat, it.lon) }, preferNativeMap = preferNativeMap,
            )
        }
        Spark(b.history, now)
    }
}

@Composable
private fun Big(text: String, zone: Int?) {
    val colors = DaftThemeTokens.colors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = colors.ink)
        if (zone != null) Text("Z$zone", style = MaterialTheme.typography.labelMedium, color = colors.muted)
    }
}

/** Power and heart rate over the last 10 minutes. */
@Composable
private fun Spark(history: List<LiveHistoryPoint>, now: Long) {
    val colors = DaftThemeTokens.colors
    val from = now - 10 * 60_000.0
    val power = history.filter { it.t >= from && it.power != null }.map { it.t to it.power!!.toDouble() }
    val hr = history.filter { it.t >= from && it.hr != null }.map { it.t to it.hr!!.toDouble() }
    if (power.size < 2 && hr.size < 2) return
    val label = daftString("beacon.last10")
    fun DrawScope.line(pts: List<Pair<Double, Double>>, color: Color) {
        if (pts.size < 2) return
        val lo = pts.minOf { it.second }
        val span = (pts.maxOf { it.second } - lo).takeIf { it > 0 } ?: 1.0
        val path = Path()
        pts.forEachIndexed { i, (t, v) ->
            val x = ((t - from) / (now - from) * size.width).toFloat()
            val y = (size.height - 4 - (v - lo) / span * (size.height - 8)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(2.dp.toPx()))
    }
    Canvas(Modifier.fillMaxWidth().height(56.dp).semantics { contentDescription = label }) {
        line(power, colors.accent)
        line(hr, colors.danger)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (power.size >= 2) Text(daftString("beacon.sparkPower"), style = MaterialTheme.typography.labelSmall, color = colors.accent)
        if (hr.size >= 2) Text(daftString("beacon.sparkHr"), style = MaterialTheme.typography.labelSmall, color = colors.danger)
        Note(daftString("beacon.last10short"))
    }
}
