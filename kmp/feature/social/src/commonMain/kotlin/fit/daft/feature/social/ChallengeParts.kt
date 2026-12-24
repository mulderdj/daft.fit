package fit.daft.feature.social

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.protocol.BlockSpec
import fit.daft.protocol.Challenge
import fit.daft.protocol.LatLon
import fit.daft.protocol.Proof
import fit.daft.protocol.WorkoutStepV2
import fit.daft.protocol.grading.QrCode
import fit.daft.sync.social.ChallengeEffort
import fit.daft.sync.social.ChallengeStanding
import fit.daft.sync.social.CircleNote
import fit.daft.sync.social.CompletedChallenge
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftQrMatrix
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.daftFocusRing
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.qrModules
import fit.daft.ui.maps.RouteMap
import fit.daft.ui.maps.RouteMapPoint
import fit.daft.ui.maps.RouteMapStyle
import fit.daft.ui.maps.RouteMetric
import fit.daft.ui.maps.RouteProfileChart
import fit.daft.ui.maps.RouteTrack
import fit.daft.ui.maps.RouteTrackPoint
import kotlinx.coroutines.launch
import kotlin.math.abs

/** What the challenge screens need from the app around them. */
class ChallengeActions(
    /** Reads an invite with the camera or from a picture; null where neither is there. */
    val scan: (() -> Unit)? = null,
    val openRide: (String) -> Unit = {},
    /** Lets the rider save a file: name, type and bytes. */
    val saveFile: ((String, String, ByteArray) -> Unit)? = null,
    val pickFile: suspend () -> Pair<String, ByteArray>? = { null },
    val preferNativeMap: Boolean = true,
)

/** An invite as a code to scan, with its link. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InviteQr(link: String, name: String, ui: CirclesController, actions: ChallengeActions) {
    val clipboard = LocalClipboardManager.current
    val modules = remember(link) { runCatching { qrModules(QrCode.qrMatrix(link)) }.getOrNull() }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DaftQrMatrix(modules, daftString("ch.qr.label", mapOf("name" to name)))
        Text(name, color = DaftThemeTokens.colors.ink, fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryAction(daftString("ch.qr.copy")) {
                clipboard.setText(AnnotatedString(link))
                ui.say("ch.qr.copied")
            }
            val save = actions.saveFile
            if (save != null && modules != null) {
                QuietAction(daftString("ch.qr.saveSvg")) { save("${fileName(name)}.svg", "image/svg+xml", qrSvg(modules, name).encodeToByteArray()) }
            }
        }
    }
}

internal fun fileName(name: String): String = name.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), "-").trim('-').ifEmpty { "daft-challenge" }

/** The code as a picture to print: black on white with the quiet edge scanners need, the name under it. */
internal fun qrSvg(modules: List<BooleanArray>, name: String): String {
    val n = modules.size + 8
    val title = name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    val path = buildString { modules.forEachIndexed { y, row -> row.forEachIndexed { x, on -> if (on) append("M${x + 4} ${y + 4}h1v1h-1z") } } }
    return """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $n ${n + 5}"><rect width="100%" height="100%" fill="#fff"/><path d="$path" fill="#000"/>""" +
        """<text x="${n / 2.0}" y="${n + 1}" font-family="sans-serif" font-size="3" text-anchor="middle" fill="#000">$title</text></svg>"""
}

/** A line on the map inside its worm; [ridden] (with a colour per point) over it. */
@Composable
internal fun SegmentMap(line: List<LatLon>, wormM: Int, preferNativeMap: Boolean, ridden: List<RouteMapPoint> = emptyList(), modifier: Modifier = Modifier) {
    val colors = DaftThemeTokens.colors
    val course = remember(line) { line.map { RouteMapPoint(it.lat, it.lon) } }
    RouteMap(
        points = ridden.ifEmpty { course },
        style = if (colors.bg.red < 0.5f) RouteMapStyle.DARK else RouteMapStyle.LIGHT,
        modifier = modifier.fillMaxWidth().height(240.dp).clip(RoundedCornerShape(DaftThemeTokens.radii.medium)),
        strokeColor = colors.accent, preferNativeMap = preferNativeMap, coursePoints = course, corridorM = wormM.toDouble(),
    )
}

/** A segment's heights, spread along its line. */
@Composable
internal fun SegmentProfile(line: List<LatLon>, heights: List<Int>, lengthM: Int) {
    if (heights.size < 2 || line.size < 2) return
    val label = daftString("ch.studio.profile")
    val track = remember(line, heights, lengthM) {
        RouteTrack(
            heights.mapIndexed { i, h ->
                val at = line[i * (line.size - 1) / (heights.size - 1)]
                RouteTrackPoint(at.lat, at.lon, distanceM = lengthM.toDouble() * i / (heights.size - 1), altitudeM = h.toDouble(), sampleIndex = i)
            },
        )
    }
    RouteProfileChart(track, setOf(RouteMetric.ELEVATION), Modifier.fillMaxWidth().semantics { contentDescription = label })
}

/** What a rider wants to know before joining: goal, medals, when, limits, the segment, the steps or the stages. */
@Composable
internal fun ChallengeDetails(controller: ChallengesController, c: Challenge, by: String, preferNativeMap: Boolean, from: CircleNote? = null) {
    val texts = challengeTexts()
    val colors = DaftThemeTokens.colors
    val block = c.spec?.block
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        c.rules.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.ink) }
        when (block) {
            is BlockSpec.Segment -> {
                val line by produceState<List<LatLon>?>(null, c.event.id) { value = controller.lineOf(c, from) }
                line?.takeIf { it.size >= 2 }?.let {
                    SegmentMap(it, block.corridorM, preferNativeMap)
                    block.elevation?.let { e -> SegmentProfile(it, e, block.lengthM) }
                }
            }
            is BlockSpec.Workout -> {
                val steps by produceState<List<WorkoutStepV2>?>(block.steps, c.event.id) { value = controller.stepsOf(c) }
                steps?.let { StepsProfile(it, daftString("ch.det.steps")) }
            }
            is BlockSpec.Quest -> block.parts.forEachIndexed { i, p ->
                val title = controller.reading(p) { challenges.definition(p)?.rules?.title }
                Text("${i + 1}. ${title ?: daftString("ch.unknownChallenge")}", style = MaterialTheme.typography.bodyMedium, color = colors.ink)
            }
            else -> Unit
        }
        Facts(texts.details(c, by))
    }
}

/** Labels with their values, one a line. */
@Composable
internal fun Facts(rows: List<Pair<String, String>>) {
    rows.forEach { (label, value) ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(label, Modifier.widthIn(min = 96.dp, max = 132.dp), style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.muted)
            Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.ink)
        }
    }
}

/** The rider's own tries at a one-ride challenge: over time, best first, each beside the best. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChallengeEffortsList(controller: ChallengesController, coordinate: String, onOpenRide: (String) -> Unit) {
    val e = controller.reading(coordinate) { challenges.efforts(coordinate) } ?: return
    val texts = challengeTexts()
    val colors = DaftThemeTokens.colors
    val scope = rememberCoroutineScope()
    var looking by remember(coordinate) { mutableStateOf<Pair<Int, Int>?>(null) }
    var found by remember(coordinate) { mutableStateOf<Int?>(null) }
    fun value(v: Double) = texts.value(e.kind, e.metric, v)
    fun date(x: ChallengeEffort) = if (x.start > 0) controller.ui.dates.date(x.start) else x.day.orEmpty()
    Column(Modifier.fillMaxWidth()) {
        Text(daftString("ch.eff.title"), style = MaterialTheme.typography.titleSmall, color = colors.ink, fontWeight = FontWeight.SemiBold)
        if (e.list.isEmpty()) {
            val progress by controller.progress.collectAsState()
            val c = controller.challenges.definition(coordinate)
            val others = progress[coordinate]?.otherSport ?: 0
            if (c != null && others > 0) {
                Note(daftString("kmp.ch.otherSport", mapOf("n" to others, "sport" to daftString("ch.sport.${c.rules.sport}"))))
                if (c.issuer == controller.myKey()) Note(daftString("kmp.ch.otherSportEdit"))
            } else {
                Note(daftString("ch.eff.none"))
            }
        }
        if (e.list.size > 1) EffortTrend(e.list, e.best, e.lowerIsBetter)
        e.list.forEach { x ->
            val best = e.best?.rideId == x.rideId
            val gap = abs(x.value - (e.best?.value ?: x.value))
            val open = daftString("ch.eff.open", mapOf("date" to date(x)))
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).daftFocusRing().clickable(role = Role.Button, onClickLabel = open) { onOpenRide(x.rideId) },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(date(x), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
                Text(value(x.value), style = DaftNumericStyles.value(DaftThemeTokens.labelFont), color = colors.ink)
                when {
                    best -> Tag(daftString("ch.eff.pb"))
                    // a gap too small to show reads as equal, never as "+0:00"
                    gap > 0 && value(gap) != value(1e-9) -> Note(daftString("ch.eff.gap", mapOf("gap" to (if (e.lowerIsBetter) "+" else "−") + value(gap))))
                    else -> Note(daftString("ch.eff.same"))
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            QuietAction(daftString("ch.eff.scan"), enabled = looking == null) {
                found = null
                looking = 0 to 0
                scope.launch {
                    try {
                        found = runCatching { controller.findEfforts(coordinate) { done, total -> looking = done to total } }.getOrDefault(0)
                    } finally {
                        looking = null
                    }
                }
            }
            val said = looking?.let { (done, total) -> daftString("ch.eff.scanning", mapOf("done" to done, "total" to total)) }
                ?: found?.let { daftString("ch.eff.scanDone", mapOf("n" to it)) }
            said?.let { Note(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        }
    }
}

@Composable
private fun EffortTrend(list: List<ChallengeEffort>, best: ChallengeEffort?, lowerIsBetter: Boolean) {
    val colors = DaftThemeTokens.colors
    val label = daftString("ch.eff.trend")
    val pts = remember(list) { list.sortedBy { it.start } }
    Canvas(Modifier.fillMaxWidth().height(72.dp).semantics { contentDescription = label }) {
        val pad = 6.dp.toPx()
        val from = pts.first().start
        val span = (pts.last().start - from).coerceAtLeast(1)
        val lo = pts.minOf { it.value }
        val range = pts.maxOf { it.value } - lo
        fun at(e: ChallengeEffort): Offset {
            val share = if (range > 0) (e.value - lo) / range else 0.5
            return Offset(pad + (e.start - from).toFloat() / span * (size.width - 2 * pad), pad + ((if (lowerIsBetter) share else 1 - share) * (size.height - 2 * pad)).toFloat())
        }
        val line = Path().apply { pts.forEachIndexed { i, e -> at(e).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } } }
        drawPath(line, colors.muted, style = Stroke(1.5.dp.toPx()))
        pts.forEach { e -> (e.rideId == best?.rideId).let { drawCircle(if (it) colors.accent else colors.muted, (if (it) 4.5.dp else 2.5.dp).toPx(), at(e)) } }
    }
}

/** The challenge among the circle's members, from the medals they published; [top] keeps the first few. */
@Composable
internal fun ChallengeStandings(controller: ChallengesController, circle: String, c: Challenge, top: Int = 0) {
    val at by controller.revision.collectAsState()
    var rows by remember(circle, c.event.id) { mutableStateOf<List<ChallengeStanding>?>(null) }
    LaunchedEffect(circle, c.event.id, at) { rows = controller.standings(circle, c) }
    val list = rows?.let { if (top > 0) it.take(top) else it }
    if (top > 0 && list.isNullOrEmpty()) return
    val texts = challengeTexts()
    val colors = DaftThemeTokens.colors
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(daftString("ch.board.title"), style = MaterialTheme.typography.titleSmall, color = colors.ink, fontWeight = FontWeight.SemiBold)
        when {
            list == null -> Note(daftString("ch.board.loading"))
            list.isEmpty() -> Note(daftString("ch.board.none"))
            else -> list.forEachIndexed { i, r ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${i + 1}", Modifier.widthIn(min = 20.dp), style = DaftNumericStyles.value(DaftThemeTokens.labelFont), color = colors.muted)
                    Text(controller.nameIn(circle, r.athlete), Modifier.weight(1f), color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(texts.tier(r.medal), color = colors.ink, style = MaterialTheme.typography.bodyMedium)
                    val spec = c.spec
                    if (r.value != null && spec != null && spec.block !is BlockSpec.Quest) {
                        Text(texts.value(spec, r.value), style = DaftNumericStyles.value(DaftThemeTokens.labelFont), color = colors.ink)
                    }
                }
            }
        }
        if (top == 0) Note(daftString("ch.board.note"))
    }
}

/** On a ride's page: the challenges it completes, and publishing their awards. Nothing when there are none. */
@Composable
fun RideChallengesCard(controller: ChallengesController, rideId: String) {
    val at by controller.revision.collectAsState()
    var done by remember(rideId) { mutableStateOf<List<CompletedChallenge>>(emptyList()) }
    LaunchedEffect(rideId, at) { runCatching { controller.completedBy(rideId) }.onSuccess { done = it } }
    if (done.isEmpty()) return
    val texts = challengeTexts()
    val colors = DaftThemeTokens.colors
    DaftCard {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DaftSectionHeader(daftString("ch.done.title"))
            done.forEach { d ->
                val medal = texts.tier(d.medal)
                val from = d.upgradedFrom
                val best = d.best
                val headline = when {
                    from != null -> daftString("ch.done.upgraded", mapOf("from" to texts.tier(from), "to" to medal))
                    best != null -> daftString("ch.done.belowBest", mapOf("medal" to medal, "best" to texts.tier(best)))
                    d.claimed -> daftString("ch.done.completed")
                    else -> daftString("ch.done.earnedLocal", mapOf("medal" to medal))
                }
                Column {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        EmblemBadge(d.medal, d.challenge.rules.emblem, 40.dp)
                        Column(Modifier.weight(1f)) {
                            Text(headline, color = colors.ink, fontWeight = FontWeight.SemiBold)
                            Note("${d.challenge.rules.title} · ${texts.headline(d.challenge, d.proof)}")
                        }
                    }
                    if (d.claimed) Tag(daftString("ch.done.published")) else SecondaryAction(daftString("ch.done.publishAward")) { controller.publishAward(d.challenge.coordinate, rideId) }
                }
            }
        }
    }
}

/** What was measured for an award. */
@Composable
internal fun proofFacts(p: Proof): List<Pair<String, String>> {
    val pct: @Composable (Any) -> String = { daftString("ch.unit.pct", mapOf("n" to it)) }
    return listOfNotNull(
        daftString("ch.details.duration") to daftString("ch.unit.min", mapOf("n" to decimals(p.durationS / 60.0, 0))),
        p.compliancePct?.let { daftString("ch.details.compliance") to pct(it) },
        p.cardiacDriftPct?.let { daftString("ch.details.drift") to pct(decimals(it, 1)) },
        p.minWbalPct?.let { daftString("ch.details.wbal") to pct(it) },
        p.distanceM?.let { daftString("ch.details.distance") to daftString("ch.unit.km", mapOf("n" to decimals(it / 1000.0, 1, fixed = true))) },
        p.climbM?.let { daftString("ch.details.climb") to daftString("ch.unit.m", mapOf("n" to it)) },
        p.sessions?.let { daftString("ch.details.sessions") to "$it" },
        daftString("ch.details.file") to p.fitSha256Prefix,
    )
}
