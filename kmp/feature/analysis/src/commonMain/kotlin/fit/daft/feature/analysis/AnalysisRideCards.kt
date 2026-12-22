package fit.daft.feature.analysis

import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.text.rememberTextMeasurer
import fit.daft.ui.charts.ChartFrame
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fit.daft.training.analysis.Insights
import fit.daft.training.analysis.RideAnalysis
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import kotlin.math.roundToInt

/*
 * The ride cards of the Capacitor activity page (views/analysis/ride-cards.js and the
 * insight charts): Rep by rep, Heart-rate recovery, Power and heart rate, Endurance,
 * W′ balance and hard efforts, Best efforts, Time in zones. Each shows only when the
 * ride has the data for it.
 */

@Composable
private fun CardTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = DaftThemeTokens.colors.ink)
}

@Composable
private fun CardNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.muted)
}

@Composable
private fun Legend(items: List<Pair<Color, String>>) {
    Row(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
        items.forEach { (c, label) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.size(10.dp, 3.dp).background(c))
                Text(label, style = MaterialTheme.typography.labelSmall, color = DaftThemeTokens.colors.muted)
            }
        }
    }
}

/** Fact tile of the Endurance and W′ cards: label, big value, small note. */
@Composable
private fun Fact(label: String, value: String, unit: String?, note: String?, modifier: Modifier = Modifier) {
    val colors = DaftThemeTokens.colors
    Column(
        modifier
            .clip(RoundedCornerShape(DaftThemeTokens.radii.medium))
            .background(colors.recessed)
            .padding(DaftThemeTokens.spacing.s2),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(label.uppercase(), style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(value, style = DaftNumericStyles.hero(DaftThemeTokens.displayFont).copy(fontSize = MaterialTheme.typography.headlineSmall.fontSize), color = colors.ink)
            if (unit != null) Text(unit, style = MaterialTheme.typography.labelSmall, color = colors.muted, modifier = Modifier.padding(bottom = 3.dp))
        }
        if (note != null) Text(note, style = MaterialTheme.typography.labelSmall, color = colors.muted)
    }
}

/** Rep by rep: average power per effort (bars) against the target, heart rate on the right scale. */
@Composable
internal fun RepByRepCard(efforts: List<Insights.EffortSummary>, reps: List<Insights.RepSummary>) {
    val bars = efforts.filter { it.avgPower != null }
    if (bars.size < 2) return
    val colors = DaftThemeTokens.colors
    val targets = bars.indices.map { i -> reps.getOrNull(i)?.planned }
    val maxP = (bars.maxOf { it.avgPower!! }.toDouble()).coerceAtLeast(targets.filterNotNull().maxOrNull() ?: 0.0).coerceAtLeast(1.0) * 1.1
    val hrs = bars.map { it.avgHr }
    val hrMin = (hrs.filterNotNull().minOrNull() ?: 0) - 10
    val hrMax = (hrs.filterNotNull().maxOrNull() ?: 1) + 5
    val measurer = rememberTextMeasurer()
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            CardTitle(daftString("analysis.repsTitle"))
            Canvas(
                Modifier.fillMaxWidth().height(160.dp).semantics {
                    contentDescription = bars.mapIndexed { i, b -> "${i + 1}: ${b.avgPower} W" + (b.avgHr?.let { ", $it bpm" } ?: "") }.joinToString("; ")
                },
            ) {
                val l = 30.dp.toPx(); val r = 26.dp.toPx(); val bt = 14.dp.toPx(); val tp = 4.dp.toPx()
                val ih = size.height - bt - tp; val iw = size.width - l - r
                for (t in ChartFrame.ticks(0.0, maxP, 4)) {
                    val yy = tp + ih * (1f - (t / maxP).toFloat())
                    drawLine(colors.line.copy(alpha = 0.5f), Offset(l, yy), Offset(l + iw, yy), 1f)
                    with(ChartFrame) { label(measurer, ChartFrame.format(t), l - 4.dp.toPx(), yy, colors.muted, 10f, align = 1) }
                }
                if (hrMax > hrMin) for (t in ChartFrame.ticks(hrMin.toDouble(), hrMax.toDouble(), 3)) {
                    val yy = tp + ih * (1f - ((t - hrMin) / (hrMax - hrMin)).toFloat())
                    with(ChartFrame) { label(measurer, ChartFrame.format(t), l + iw + 4.dp.toPx(), yy, colors.chartHr, 10f, align = -1) }
                }
                bars.indices.forEach { i -> with(ChartFrame) { label(measurer, "${i + 1}", l + iw / bars.size * (i + 0.5f), size.height - bt / 2f, colors.muted, 10f, align = 0) } }
                inset(l, tp, r, bt) {
                val slot = size.width / bars.size
                val bw = slot * 0.6f
                fun y(p: Double) = size.height * (1f - (p / maxP).toFloat())
                bars.forEachIndexed { i, b ->
                    val x = slot * i + (slot - bw) / 2
                    val top = y(b.avgPower!!.toDouble())
                    drawRect(colors.accent, topLeft = Offset(x, top), size = Size(bw, size.height - top))
                    targets[i]?.let { t ->
                        drawLine(colors.ink, Offset(x - 2f, y(t)), Offset(x + bw + 2f, y(t)), strokeWidth = 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f)))
                    }
                }
                if (hrs.count { it != null } >= 2 && hrMax > hrMin) {
                    val path = Path()
                    var started = false
                    hrs.forEachIndexed { i, h ->
                        if (h == null) return@forEachIndexed
                        val px = slot * i + slot / 2
                        val py = size.height * (1f - (h - hrMin).toFloat() / (hrMax - hrMin))
                        if (!started) path.moveTo(px, py) else path.lineTo(px, py)
                        started = true
                        drawCircle(colors.chartHr, 3.dp.toPx(), Offset(px, py))
                    }
                    drawPath(path, colors.chartHr, style = Stroke(2.dp.toPx()))
                }
                }
            }
            Legend(listOf(colors.accent to daftString("analysis.power"), colors.ink to daftString("ride.target"), colors.chartHr to daftString("analysis.avgHr")))
            CardNote(daftString("analysis.repsRideNote"))
        }
    }
}

/** Heart-rate recovery: the drop in the 60 s after each effort. */
@Composable
internal fun HrRecoveryCard(items: List<Insights.HrRecoveryItem>) {
    if (items.none { it.drop60s != null }) return
    val colors = DaftThemeTokens.colors
    val maxDrop = (items.mapNotNull { it.drop60s }.maxOrNull() ?: 1).coerceAtLeast(1)
    val measurer = rememberTextMeasurer()
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            CardTitle(daftString("analysis.recoveryTitle"))
            Canvas(
                Modifier.fillMaxWidth().height(120.dp).semantics {
                    contentDescription = items.mapIndexed { i, r -> "${i + 1}: ${r.drop60s ?: "-"} bpm" }.joinToString("; ")
                },
            ) {
                val l = 30.dp.toPx(); val bt = 14.dp.toPx(); val tp = 4.dp.toPx()
                val ih = size.height - bt - tp; val iw = size.width - l - 4.dp.toPx()
                for (t in ChartFrame.ticks(0.0, maxDrop.toDouble(), 3)) {
                    val yy = tp + ih * (1f - (t / maxDrop).toFloat())
                    drawLine(colors.line.copy(alpha = 0.5f), Offset(l, yy), Offset(l + iw, yy), 1f)
                    with(ChartFrame) { label(measurer, ChartFrame.format(t), l - 4.dp.toPx(), yy, colors.muted, 10f, align = 1) }
                }
                val slot = iw / items.size
                val bw = slot * 0.6f
                items.forEachIndexed { i, r ->
                    with(ChartFrame) { label(measurer, "${i + 1}", l + slot * (i + 0.5f), size.height - bt / 2f, colors.muted, 10f, align = 0) }
                    val d = r.drop60s ?: return@forEachIndexed
                    val h = ih * d.toFloat() / maxDrop
                    drawRect(colors.good, topLeft = Offset(l + slot * i + (slot - bw) / 2, tp + ih - h), size = Size(bw, h))
                }
            }
            Legend(listOf(colors.good to daftString("analysis.recoveryKey")))
            CardNote(daftString("analysis.recoveryNote"))
        }
    }
}

/** Power and heart rate: every 30 s as a point, first half blue, second half red. */
@Composable
internal fun PowerHrCard(points: List<Insights.PowerHrPoint>) {
    if (points.size < 4) return
    val colors = DaftThemeTokens.colors
    val half = points.size / 2
    val pMin = points.minOf { it.power }
    val pMax = points.maxOf { it.power }.coerceAtLeast(pMin + 1)
    val hMin = points.minOf { it.hr }
    val hMax = points.maxOf { it.hr }.coerceAtLeast(hMin + 1)
    val first = colors.link
    val second = colors.chartHr
    val measurer = rememberTextMeasurer()
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            CardTitle(daftString("analysis.powerHrTitle"))
            Canvas(Modifier.fillMaxWidth().height(170.dp)) {
                val l = 30.dp.toPx(); val bt = 16.dp.toPx(); val tp = 6.dp.toPx(); val rr = 8.dp.toPx()
                val iw = size.width - l - rr; val ih = size.height - bt - tp
                fun px(w: Double) = l + iw * ((w - pMin) / (pMax - pMin)).toFloat()
                fun py(h: Double) = tp + ih * (1f - ((h - hMin) / (hMax - hMin)).toFloat())
                for (t in ChartFrame.ticks(hMin.toDouble(), hMax.toDouble(), 3)) {
                    drawLine(colors.line.copy(alpha = 0.5f), Offset(l, py(t)), Offset(l + iw, py(t)), 1f)
                    with(ChartFrame) { label(measurer, ChartFrame.format(t), l - 4.dp.toPx(), py(t), colors.muted, 10f, align = 1) }
                }
                for (t in ChartFrame.ticks(pMin.toDouble(), pMax.toDouble(), 4)) {
                    with(ChartFrame) { label(measurer, "${ChartFrame.format(t)} W", px(t), size.height - bt / 2f, colors.muted, 10f, align = 0) }
                }
                with(ChartFrame) { label(measurer, "bpm", l - 4.dp.toPx(), tp, colors.muted, 9f, align = 1) }
                points.forEachIndexed { i, p ->
                    drawCircle(if (i < half) first else second, 2.5.dp.toPx(), Offset(px(p.power.toDouble()), py(p.hr.toDouble())), alpha = 0.8f)
                }
            }
            Legend(listOf(first to daftString("analysis.firstHalf"), second to daftString("analysis.secondHalf")))
            CardNote(daftString("analysis.powerHrNote"))
        }
    }
}

/** Endurance: decoupling and efficiency factor. */
@Composable
internal fun EnduranceCard(ef: Double?, decoupling: Double?) {
    val hasDec = decoupling != null && decoupling.isFinite()
    val hasEf = ef != null && ef.isFinite()
    if (!hasDec && !hasEf) return
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            CardTitle(daftString("analysis.endurance"))
            Row(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                if (hasDec) {
                    Fact(
                        daftString("analysis.decoupling"), AnalysisFormatters.formatOneDec(decoupling!!), "%",
                        daftString(if (decoupling < 5) "rcd.steadyPower" else "rcd.driftPower"), Modifier.weight(1f),
                    )
                }
                if (hasEf) Fact(daftString("analysis.efficiencyFactor"), AnalysisFormatters.formatTwoDec(ef!!), null, daftString("rcd.efNote"), Modifier.weight(1f))
            }
            if (hasDec) CardNote(daftString("rcd.decNote"))
        }
    }
}

private fun kj(joules: Number): String = AnalysisFormatters.formatOneDec(joules.toDouble() / 1000.0)

/** W′ balance and hard efforts: the lowest W′ and each match; tap a match to see it on the chart. */
@Composable
internal fun WbalCard(wbal: RideAnalysis.WbalResult?, ftp: Double, onFocus: (Int, Int) -> Unit) {
    if (wbal == null) return
    val colors = DaftThemeTokens.colors
    var lowAt = 0
    var low = Int.MAX_VALUE
    wbal.series.forEachIndexed { i, v -> if (v != null && v < low) { low = v; lowAt = i } }
    val pct = if (wbal.wprime > 0) (wbal.min / wbal.wprime * 100).roundToInt() else 0
    val fromFtp = wbal.cp.roundToInt() == ftp.roundToInt()
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            CardTitle(daftString("analysis.wbalMatches"))
            Row(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                Fact(
                    daftString("analysis.lowest"), kj(wbal.min), "kJ",
                    daftString("rcd.ofWprime", mapOf("pct" to pct, "time" to AnalysisFormatters.clock(lowAt))), Modifier.weight(1f),
                )
                Fact(daftString("analysis.matches"), "${wbal.matches.size}", null, null, Modifier.weight(1f))
            }
            if (wbal.matches.isEmpty()) {
                CardNote(daftString("rcd.noMatches", mapOf("basis" to if (fromFtp) "FTP" else "CP")))
            }
            wbal.matches.forEachIndexed { i, m ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(DaftThemeTokens.radii.small))
                        .clickable(onClickLabel = daftString("rcd.zoomMatch", mapOf("n" to i + 1))) { onFocus(m.start, m.end) }
                        .padding(horizontal = DaftThemeTokens.spacing.s2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(daftString("rcd.match", mapOf("n" to i + 1)), style = MaterialTheme.typography.bodyMedium, color = colors.ink, modifier = Modifier.weight(1f))
                    Text(AnalysisFormatters.clock(m.start), style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.ink, modifier = Modifier.width(72.dp))
                    Text("${kj(m.cost)} kJ", style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.ink)
                }
            }
            CardNote(
                daftString(if (fromFtp) "rcd.withFtp" else "rcd.withModel", mapOf("cp" to wbal.cp.roundToInt(), "wp" to kj(wbal.wprime))) +
                    " " + daftString("rcd.matchDef"),
            )
        }
    }
}

/** Best efforts, with "Best ever" / "Best in 6 weeks" badges. */
@Composable
internal fun BestEffortsCard(bests: List<RideAnalysis.BestEffortEntry>) {
    if (bests.isEmpty()) return
    val colors = DaftThemeTokens.colors
    DaftCard {
        Column {
            CardTitle(daftString("analysis.bestEfforts"))
            bests.forEachIndexed { i, b ->
                if (i > 0) HorizontalDivider(color = colors.line)
                Row(Modifier.fillMaxWidth().padding(vertical = DaftThemeTokens.spacing.s2), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        b.label.ifBlank { AnalysisFormatters.formatBestDuration(b.seconds) },
                        style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted, modifier = Modifier.width(72.dp),
                    )
                    Text("${b.watts}", style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont).copy(fontSize = MaterialTheme.typography.titleLarge.fontSize), color = colors.ink)
                    Text(" W", style = MaterialTheme.typography.labelSmall, color = colors.muted, modifier = Modifier.weight(1f))
                    val badge = when (b.record) {
                        "all" -> daftString("analysis.bestEver")
                        "recent" -> daftString("analysis.best6Weeks")
                        else -> null
                    }
                    if (badge != null) {
                        Text(
                            badge.uppercase(),
                            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.good,
                            modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(colors.recessed).padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

/** Time in zones: power, then heart rate. */
@Composable
internal fun TimeInZonesCard(power: List<RideAnalysis.ZoneBucket>?, hr: List<RideAnalysis.ZoneBucket>?, modifier: Modifier = Modifier) {
    if (power.isNullOrEmpty() && hr.isNullOrEmpty()) return
    val colors = DaftThemeTokens.colors
    val palette = DaftThemeTokens.zones
    @Composable
    fun block(title: String, zones: List<RideAnalysis.ZoneBucket>, hrScale: Boolean) {
        val total = zones.sumOf { it.seconds }.coerceAtLeast(1)
        Text(title.uppercase(), style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted, modifier = Modifier.padding(top = DaftThemeTokens.spacing.s2))
        zones.forEachIndexed { i, z ->
            Row(Modifier.fillMaxWidth().heightIn(min = 22.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                Text("${z.short} ${z.name}", style = MaterialTheme.typography.bodySmall, color = colors.ink, maxLines = 1, modifier = Modifier.width(128.dp))
                Box(Modifier.weight(1f).height(10.dp).clip(RoundedCornerShape(2.dp)).background(colors.recessed)) {
                    // Heart-rate zones 1-5 take the power palette's 1, 2, 3, 4 and 6 hues, as on the web.
                    val zone = if (hrScale) listOf(1, 2, 3, 4, 6).getOrElse(i) { 7 } else i + 1
                    Box(Modifier.fillMaxWidth((z.seconds.toFloat() / total).coerceIn(0f, 1f)).height(10.dp).background(palette.fillColor(zone)))
                }
                Text(AnalysisFormatters.clock(z.seconds), style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.ink, modifier = Modifier.width(56.dp))
            }
        }
    }
    DaftCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            CardTitle(daftString("analysis.timeInZones"))
            if (!power.isNullOrEmpty()) block(daftString("analysis.power"), power, hrScale = false)
            if (!hr.isNullOrEmpty()) block(daftString("analysis.heartRate"), hr, hrScale = true)
        }
    }
}

/** One interval's details, as the web app's interval table: label to value, "–" when the ride didn't record it. */
@Composable
internal fun intervalDetailItems(
    st: RideAnalysis.IntervalMetrics,
    rep: RideAnalysis.PlannedRepComparison?,
    isWork: Boolean,
    isRun: Boolean,
    hasPower: Boolean,
    planned: Boolean,
): List<Pair<String, String>> {
    fun signed(v: Double, digits: Int = 0): String {
        val text = if (digits == 0) "${kotlin.math.round(v).toInt()}" else fit.daft.domain.math.jsRoundDecimals(v, digits).toString()
        return if (v > 0) "+$text" else text
    }
    val items = mutableListOf<Pair<String, String>>()
    val speed = st.avgSpeed
    if (isRun && speed != null && speed > 0.0) {
        items += daftString("analysis.pace") to "${AnalysisFormatters.formatPaceFromSpeed(speed)} /km"
    }
    if (hasPower) {
        items += daftString("analysis.np") to (st.np?.let { "$it W" } ?: "–")
        // A run's power (a watch's or a pod's) isn't measured against the bike's FTP.
        if (!isRun) items += "% FTP" to (st.pctFtp?.let { "${kotlin.math.round(it).toInt()} %" } ?: "–")
    }
    if (planned && hasPower && isWork) {
        items += "± target" to (rep?.delta?.let { signed(it.toDouble()) + " W" } ?: "–")
        items += daftString("analysis.onTarget") to (st.adherence?.let { "$it %" } ?: "–")
    }
    if (hasPower) items += daftString("analysis.fade") to (st.fade?.let { signed(it * 100.0, 1) + " %" } ?: "–")
    items += daftString("analysis.hr") to (st.avgHr?.let { hr -> "$hr" + (st.maxHr?.let { " / $it" } ?: "") + " bpm" } ?: "–")
    items += daftString("analysis.hrDrift") to (st.hrDrift?.let { signed(it, 1) + " bpm" } ?: "–")
    // A run's cadence in steps a minute (the file keeps strides).
    items += daftString("analysis.cadence") to (st.avgCadence?.let { if (isRun) "${it * 2} spm" else "$it rpm" } ?: "–")
    return items
}

@Composable
internal fun IntervalDetails(items: List<Pair<String, String>>) {
    val colors = DaftThemeTokens.colors
    Column(Modifier.fillMaxWidth().padding(start = 24.dp, top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
                pair.forEach { (label, value) ->
                    Column(Modifier.weight(1f)) {
                        Text(label.uppercase(), style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted, maxLines = 1)
                        Text(value, style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.ink, maxLines = 1)
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}
