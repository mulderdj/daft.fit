package fit.daft.feature.ride

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.domain.analytics.CueLevel
import fit.daft.domain.analytics.SessionSummary
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import kotlinx.coroutines.launch
import kotlin.math.floor
import kotlin.math.roundToInt

private val PANEL_WIDTH = 260.dp

private class StatsPanel(val titleKey: String, val content: @Composable () -> Unit)

/**
 * The live statistics (Capacitor `<training-stats>`): this interval, anaerobic reserve, load, power,
 * heart, zones and best efforts. Narrow, one panel at a time with dots under them; wide, side by side.
 */
@Composable
internal fun RideStatsTile(state: RideUiState, modifier: Modifier = Modifier, scale: Float = 1f) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val s = state.summary
    val panels = listOf(
        StatsPanel("dash.thisInterval") { IntervalPanel(state) },
        StatsPanel("dash.reserve") { ReservePanel(s) },
        StatsPanel("dash.load") { LoadPanel(s) },
        StatsPanel("ride.power") {
            KpiGrid(
                listOf(
                    Kpi(daftString("dash.average"), whole(s?.avgPower), "W"),
                    Kpi(daftString("dash.max"), whole(s?.maxPower), "W"),
                    Kpi(daftString("dash.avgWkg"), two(s?.wkg)),
                    Kpi(daftString("dash.variability"), two(s?.vi)),
                ),
            )
        },
        StatsPanel("dash.heart") {
            KpiGrid(
                listOf(
                    Kpi(daftString("dash.average"), whole(s?.avgHR), "bpm"),
                    Kpi(daftString("dash.max"), whole(s?.maxHR), "bpm"),
                    Kpi(daftString("dash.efficiency"), two(s?.ef)),
                    Kpi(daftString("dash.drift"), s?.decoupling?.let { "${formatOneDecimal(it)}%" } ?: daftString("dash.after10")),
                ),
            )
        },
        StatsPanel("analysis.timeInZones") { ZonesPanel(s, state) },
        StatsPanel("analysis.bestEfforts") { BestPanel(s) },
    )
    // Larger text needs wider panels.
    val panel = PANEL_WIDTH * scale
    BoxWithConstraints(modifier.clip(shape).background(colors.surface, shape)) {
        if (maxWidth >= panel * 2) {
            Row(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
                panels.forEachIndexed { i, p ->
                    if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(colors.line))
                    PanelView(p, Modifier.width(panel).fillMaxHeight())
                }
            }
        } else {
            val pager = rememberPagerState { panels.size }
            val scope = rememberCoroutineScope()
            Column(Modifier.fillMaxSize()) {
                HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { PanelView(panels[it], Modifier.fillMaxSize()) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    panels.forEachIndexed { i, p ->
                        val here = i == pager.currentPage
                        val name = daftString(p.titleKey)
                        Box(
                            Modifier.size(width = 24.dp, height = 20.dp)
                                .clickable { scope.launch { pager.animateScrollToPage(i) } }
                                .semantics { contentDescription = name; selected = here },
                            contentAlignment = Alignment.Center,
                        ) { Box(Modifier.size(6.dp).background(if (here) colors.accent else colors.borderControl, CircleShape)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelView(panel: StatsPanel, modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(DaftThemeTokens.spacing.s2), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(daftString(panel.titleKey), style = DaftNumericStyles.label(DaftThemeTokens.labelFont), color = DaftThemeTokens.colors.muted)
        panel.content()
    }
}

@Composable
private fun IntervalPanel(state: RideUiState) {
    val colors = DaftThemeTokens.colors
    val iv = state.summary?.interval
    BigLine(whole(iv?.avgPower), daftString("dash.wAvg"), "${daftString("dash.target")} ${whole(iv?.avgTarget)} W")
    val adh = iv?.adherence
    Meter(adh?.toFloat() ?: 0f, if (adh == null) colors.muted else if (adh >= 0.8) colors.good else if (adh >= 0.5) colors.warn else colors.danger)
    Note("${adh?.let { "${(it * 100).roundToInt()}%" } ?: "--"} ${daftString("dash.adherence")}")
    if (state.cues.isEmpty() && (state.summary?.seconds ?: 0) == 0) Note(daftString("dash.pacingTips"))
    for (cue in state.cues) {
        Text(
            cue.text,
            style = MaterialTheme.typography.bodySmall,
            color = when (cue.level) { CueLevel.GOOD -> colors.good; CueLevel.INFO -> colors.ink; CueLevel.WARN -> colors.warn },
        )
    }
}

@Composable
private fun ReservePanel(s: SessionSummary?) {
    val colors = DaftThemeTokens.colors
    val pct = ((s?.wbalPct ?: 1.0) * 100).roundToInt()
    BigLine("$pct", daftString("dash.pctWbal"), s?.let { "${formatOneDecimal(it.wbal / 1000.0)} ${daftString("dash.kjLeft")}" }.orEmpty())
    Meter(pct / 100f, if (pct > 75) colors.good else if (pct > 50) colors.wbal else if (pct > 25) colors.warn else colors.danger)
    val tte = s?.timeToEmpty
    Note(
        when {
            s == null || s.seconds == 0 -> daftString("dash.fullHint")
            tte != null -> daftString("dash.draining", mapOf("time" to clock(tte.toInt())))
            s.wbalPct >= 0.995 -> daftString("dash.full")
            else -> {
                val zone = floor((1 - s.wbalPct.coerceAtLeast(0.0)) * 4).toInt().coerceIn(0, 3)
                val name = daftString(listOf("ride.wFresh", "ride.wModerate", "ride.wHeavy", "ride.wSevere")[zone]).lowercase()
                daftString("dash.refilling", mapOf("zone" to "W${zone + 1} $name"))
            }
        },
    )
    KpiGrid(
        listOf(
            Kpi(daftString("analysis.matches"), "${s?.matches ?: 0}"),
            Kpi(daftString("dash.lowest"), s?.let { "${(it.wbalMin / it.wprime * 100).roundToInt()}" } ?: "--", "%"),
            Kpi(daftString("dash.aboveFtp"), s?.aboveCPkj?.takeIf { it > 0 }?.let(::formatOneDecimal) ?: "0", "kJ"),
        ),
        columns = 3,
    )
}

@Composable
private fun LoadPanel(s: SessionSummary?) {
    val colors = DaftThemeTokens.colors
    KpiGrid(
        listOf(
            Kpi("TSS", whole(s?.tss)),
            Kpi("BikeScore", whole(s?.bikescore)),
            Kpi("IF", two(s?.intensity)),
            Kpi("NP", whole(s?.np), "W"),
            Kpi("xPower", whole(s?.xpower), "W"),
            Kpi(daftString("tile.kj.label"), whole(s?.kj), "kJ"),
        ),
        columns = 3,
    )
    val aer = s?.aerobicity
    fun share(x: Double): String = if (x > 0 && x < 0.1) "${formatOneDecimal(x * 100)}%" else "${(x * 100).roundToInt()}%"
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Note("${daftString("dash.aerobic")} ${aer?.let(::share) ?: "--"}")
        Note("${daftString("ride.zoneAnaerobic")} ${aer?.let { share(1 - it) } ?: "--"}")
    }
    Meter(aer?.toFloat() ?: 0f, colors.accent)
}

@Composable
private fun ZonesPanel(s: SessionSummary?, state: RideUiState) {
    val zones = DaftThemeTokens.zones
    val run = state.activityKind.isRun
    if (run && state.runThresholdPower == null) {
        Note(daftString("kmp.run.zones.none", mapOf("link" to daftString("settings.profileThresholds"))))
        return
    }
    val names = if (run) RUN_ZONE_KEYS else POWER_ZONE_KEYS
    names.forEachIndexed { i, key ->
        val z = s?.zones?.getOrNull(i)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Z${i + 1} ${daftString(key)}", style = MaterialTheme.typography.labelSmall, color = DaftThemeTokens.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(92.dp))
            Box(Modifier.weight(1f)) { Meter(z?.fraction?.toFloat() ?: 0f, zones.fillColor(if (run && i == 4) 6 else i + 1)) }
            Text(clock(z?.seconds ?: 0), style = MaterialTheme.typography.labelSmall, color = DaftThemeTokens.colors.muted)
        }
    }
}

@Composable
private fun BestPanel(s: SessionSummary?) {
    val best = s?.best?.filter { it.available }.orEmpty()
    if (best.isEmpty()) Note("--")
    for (b in best) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Note(b.label)
            Text("${b.watts.roundToInt()} W · ${two(b.wkg)} W/kg", style = DaftNumericStyles.value(DaftThemeTokens.labelFont), color = DaftThemeTokens.colors.ink)
        }
    }
}

private class Kpi(val label: String, val value: String, val unit: String = "")

@Composable
private fun KpiGrid(items: List<Kpi>, columns: Int = 2) {
    val colors = DaftThemeTokens.colors
    for (row in items.chunked(columns)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            for (k in row) {
                Column(Modifier.weight(1f)) {
                    Text(k.label, style = MaterialTheme.typography.labelSmall, color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(k.value, style = DaftNumericStyles.value(DaftThemeTokens.labelFont), color = colors.ink, maxLines = 1)
                        if (k.unit.isNotEmpty() && k.value != "--") Text(k.unit, style = MaterialTheme.typography.labelSmall, color = colors.muted)
                    }
                }
            }
        }
    }
}

@Composable
private fun BigLine(value: String, unit: String, side: String) {
    val colors = DaftThemeTokens.colors
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.SpaceBetween) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(value, style = DaftNumericStyles.tile(DaftThemeTokens.displayFont), color = colors.ink)
            Text(unit, style = MaterialTheme.typography.labelSmall, color = colors.muted, modifier = Modifier.padding(bottom = 5.dp))
        }
        Text(side, style = MaterialTheme.typography.labelSmall, color = colors.muted, modifier = Modifier.padding(bottom = 5.dp))
    }
}

@Composable
private fun Meter(ratio: Float, color: Color) {
    val r = ratio.coerceIn(0f, 1f)
    Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(DaftThemeTokens.colors.surface2)) {
        if (r > 0f) Box(Modifier.fillMaxWidth(r).fillMaxHeight().background(color, CircleShape))
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = DaftThemeTokens.colors.muted)
}

private fun whole(v: Double?): String = v?.takeIf { it > 0 }?.roundToInt()?.toString() ?: "--"

private fun two(v: Double?): String {
    val n = ((v?.takeIf { it > 0 } ?: return "--") * 100).roundToInt()
    return "${n / 100}.${(n % 100).toString().padStart(2, '0')}"
}

private fun clock(sec: Int): String {
    val h = sec / 3600
    val m = sec % 3600 / 60
    val s = (sec % 60).toString().padStart(2, '0')
    return if (h > 0) "$h:${m.toString().padStart(2, '0')}:$s" else "$m:$s"
}
