package fit.daft.feature.analysis

import fit.daft.ui.designsystem.rememberTerm
import fit.daft.ui.designsystem.explains
import fit.daft.ui.designsystem.DaftTermLabel
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import fit.daft.ui.designsystem.DaftUnits
import fit.daft.ui.designsystem.LocalDaftUnits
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
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import fit.daft.training.history.RunPower
import fit.daft.training.analysis.RunAnalysis
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import kotlin.math.pow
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Legend(items: List<Pair<Color, String>>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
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
    val term = rememberTerm(label)
    Column(
        modifier
            .clip(RoundedCornerShape(DaftThemeTokens.radii.medium))
            .background(colors.surface2)
            .explains(term)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        DaftTermLabel(label, term, DaftNumericStyles.label(DaftThemeTokens.labelFont), colors.muted)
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
    val hrTop = bars.map { it.maxHr }
    val hrMin = (hrs.filterNotNull().minOrNull() ?: 0) - 10
    val hrMax = ((hrTop + hrs).filterNotNull().maxOrNull() ?: 1) + 5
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
                fun hrLine(values: List<Int?>, dashed: Boolean) {
                    if (values.count { it != null } < 2 || hrMax <= hrMin) return
                    val path = Path()
                    var started = false
                    values.forEachIndexed { i, h ->
                        if (h == null) return@forEachIndexed
                        val px = slot * i + slot / 2
                        val py = size.height * (1f - (h - hrMin).toFloat() / (hrMax - hrMin))
                        if (!started) path.moveTo(px, py) else path.lineTo(px, py)
                        started = true
                        if (!dashed) drawCircle(colors.chartHr, 3.dp.toPx(), Offset(px, py))
                    }
                    val stroke = if (dashed) Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx()))) else Stroke(2.dp.toPx())
                    drawPath(path, colors.chartHr, style = stroke)
                }
                hrLine(hrTop, dashed = true)
                hrLine(hrs, dashed = false)
                }
            }
            Legend(listOf(colors.accent to daftString("analysis.power"), colors.ink to daftString("ride.target"), colors.chartHr to daftString("analysis.avgHr"), colors.chartHr.copy(alpha = 0.6f) to daftString("analysis.maxHr")))
            CardNote(daftString("analysis.repsRideNote"))
        }
    }
}

/** Rep by rep for a run, as Capacitor repsChart(run): pace per rep as bars (taller is faster), average and highest heart rate on the right scale. */
@Composable
internal fun RunRepByRepCard(analysis: RideAnalysis.RideAnalysisResult) {
    val reps = analysis.intervals.filter { it.interval.kind == "work" }.mapNotNull { it.stats }
    if (reps.size < 2 || reps.none { (it.pace ?: 0.0) > 0.0 }) return
    val colors = DaftThemeTokens.colors
    val speeds = reps.map { st -> st.pace?.takeIf { it > 0.0 }?.let { 1000.0 / it } }
    val lo = (speeds.filterNotNull().minOrNull() ?: 0.0) * 0.9
    val hi = (speeds.filterNotNull().maxOrNull() ?: 1.0) * 1.03
    val hrAll = reps.flatMap { listOfNotNull(it.avgHr, it.maxHr) }
    val hrMin = (hrAll.minOrNull() ?: 0) - 10
    val hrMax = (hrAll.maxOrNull() ?: 1) + 5
    val measurer = rememberTextMeasurer()
    fun pace(v: Double) = RunAnalysis.fmtPace(1000.0 / v)
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            CardTitle(daftString("analysis.repsTitle"))
            Canvas(
                Modifier.fillMaxWidth().height(160.dp).semantics {
                    contentDescription = reps.mapIndexed { i, r -> "${i + 1}: ${RunAnalysis.fmtPace(r.pace)} /km" + (r.avgHr?.let { ", $it bpm" } ?: "") }.joinToString("; ")
                },
            ) {
                val l = 38.dp.toPx(); val r = 26.dp.toPx(); val bt = 14.dp.toPx(); val tp = 4.dp.toPx()
                val ih = size.height - bt - tp; val iw = size.width - l - r
                fun yOf(v: Double) = tp + ih * (1f - ((v - lo) / (hi - lo)).toFloat())
                for (t in ChartFrame.ticks(lo, hi, 4)) {
                    if (t < lo || t > hi) continue
                    val yy = yOf(t)
                    drawLine(colors.line.copy(alpha = 0.5f), Offset(l, yy), Offset(l + iw, yy), 1f)
                    with(ChartFrame) { label(measurer, pace(t), l - 4.dp.toPx(), yy, colors.muted, 10f, align = 1) }
                }
                if (hrAll.isNotEmpty() && hrMax > hrMin) for (t in ChartFrame.ticks(hrMin.toDouble(), hrMax.toDouble(), 3)) {
                    val yy = tp + ih * (1f - ((t - hrMin) / (hrMax - hrMin)).toFloat())
                    with(ChartFrame) { label(measurer, ChartFrame.format(t), l + iw + 4.dp.toPx(), yy, colors.chartHr, 10f, align = -1) }
                }
                val slot = iw / reps.size
                val bw = slot * 0.6f
                reps.indices.forEach { i -> with(ChartFrame) { label(measurer, "${i + 1}", l + slot * (i + 0.5f), size.height - bt / 2f, colors.muted, 10f, align = 0) } }
                speeds.forEachIndexed { i, v ->
                    if (v == null) return@forEachIndexed
                    val top = yOf(v)
                    drawRect(colors.accent, topLeft = Offset(l + slot * i + (slot - bw) / 2, top), size = Size(bw, tp + ih - top))
                }
                fun hrLine(values: List<Int?>, width: Float, dashed: Boolean) {
                    if (values.count { it != null } < 2 || hrMax <= hrMin) return
                    val path = Path()
                    var started = false
                    values.forEachIndexed { i, h ->
                        if (h == null) return@forEachIndexed
                        val px = l + slot * (i + 0.5f)
                        val py = tp + ih * (1f - (h - hrMin).toFloat() / (hrMax - hrMin))
                        if (!started) path.moveTo(px, py) else path.lineTo(px, py)
                        started = true
                        if (!dashed) drawCircle(colors.chartHr, 3.dp.toPx(), Offset(px, py))
                    }
                    drawPath(
                        path, colors.chartHr,
                        style = Stroke(width, pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(4f, 6f)) else null),
                    )
                }
                hrLine(reps.map { it.avgHr }, 2.dp.toPx(), dashed = false)
                hrLine(reps.map { it.maxHr }, 1.dp.toPx(), dashed = true)
            }
            val keys = buildList {
                add(colors.accent to daftString("analysis.pace"))
                if (hrAll.isNotEmpty()) {
                    add(colors.chartHr to daftString("analysis.avgHr"))
                    add(colors.chartHr.copy(alpha = 0.6f) to daftString("analysis.maxHr"))
                }
            }
            Legend(keys)
            CardNote(daftString("analysis.repsRunNote"))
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
                    val h = ih * d.coerceAtLeast(0).toFloat() / maxDrop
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
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                if (hasDec) {
                    Fact(
                        daftString("analysis.decoupling"), AnalysisFormatters.formatOneDec(decoupling!!), "%",
                        daftString(if (decoupling < 5) "rcd.steadyPower" else "rcd.driftPower"), Modifier.weight(1f).fillMaxHeight(),
                    )
                }
                if (hasEf) Fact(daftString("analysis.efficiencyFactor"), AnalysisFormatters.formatTwoDec(ef!!), null, daftString("rcd.efNote"), Modifier.weight(1f).fillMaxHeight())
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
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                Fact(
                    daftString("analysis.lowest"), kj(wbal.min), "kJ",
                    daftString("rcd.ofWprime", mapOf("pct" to pct, "time" to AnalysisFormatters.clock(lowAt))), Modifier.weight(1f).fillMaxHeight(),
                )
                Fact(daftString("analysis.matches"), "${wbal.matches.size}", null, null, Modifier.weight(1f).fillMaxHeight())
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
                    Text(AnalysisFormatters.clock(m.start), style = DaftNumericStyles.value(DaftThemeTokens.labelFont), color = colors.ink, modifier = Modifier.width(72.dp))
                    Text("${kj(m.cost)} kJ", style = DaftNumericStyles.value(DaftThemeTokens.labelFont), color = colors.ink)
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
                        style = DaftNumericStyles.label(DaftThemeTokens.labelFont), color = colors.muted, modifier = Modifier.width(72.dp),
                    )
                    Text("${b.watts}", style = DaftNumericStyles.value(DaftThemeTokens.labelFont).copy(fontSize = MaterialTheme.typography.titleLarge.fontSize), color = colors.ink)
                    Text(" W", style = MaterialTheme.typography.labelSmall, color = colors.muted, modifier = Modifier.weight(1f))
                    val badge = when (b.record) {
                        "all" -> daftString("analysis.bestEver")
                        "recent" -> daftString("analysis.best6Weeks")
                        else -> null
                    }
                    if (badge != null) {
                        Text(
                            badge,
                            style = DaftNumericStyles.label(DaftThemeTokens.labelFont), color = colors.good,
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
internal fun TimeInZonesCard(power: List<RideAnalysis.ZoneBucket>?, hr: List<RideAnalysis.ZoneBucket>?, modifier: Modifier = Modifier, runPower: RunPower.Threshold? = null, isRun: Boolean = false, hasRunPower: Boolean = false) {
    if (power.isNullOrEmpty() && hr.isNullOrEmpty() && !hasRunPower) return
    val colors = DaftThemeTokens.colors
    val palette = DaftThemeTokens.zones
    @Composable
    fun block(title: String, zones: List<RideAnalysis.ZoneBucket>, hrScale: Boolean) {
        val total = zones.sumOf { it.seconds }.coerceAtLeast(1)
        Text(title, style = DaftNumericStyles.label(DaftThemeTokens.labelFont), color = colors.muted, modifier = Modifier.padding(top = DaftThemeTokens.spacing.s2))
        zones.forEachIndexed { i, z ->
            Row(Modifier.fillMaxWidth().heightIn(min = 22.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                Text("${z.short} ${z.name}", style = MaterialTheme.typography.bodySmall, color = colors.ink, maxLines = 1, modifier = Modifier.width(128.dp))
                Box(Modifier.weight(1f).height(10.dp).clip(RoundedCornerShape(2.dp)).background(colors.recessed)) {
                    // Heart-rate zones 1-5 take the power palette's 1, 2, 3, 4 and 6 hues, as on the web.
                    val zone = if (hrScale) listOf(1, 2, 3, 4, 6).getOrElse(i) { 7 } else i + 1
                    Box(Modifier.fillMaxWidth((z.seconds.toFloat() / total).coerceIn(0f, 1f)).height(10.dp).background(palette.fillColor(zone)))
                }
                Text(AnalysisFormatters.clock(z.seconds), style = DaftNumericStyles.value(DaftThemeTokens.labelFont), color = colors.ink, modifier = Modifier.width(56.dp))
            }
        }
    }
    DaftCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            CardTitle(daftString("analysis.timeInZones"))
            // A run has five power zones, as its heart rate.
            if (!power.isNullOrEmpty()) block(daftString("analysis.power"), power, hrScale = isRun)
            if (hasRunPower) {
                val profile = daftString("settings.profileThresholds")
                val key = if (runPower == null) "none" else runPower.source.name.lowercase()
                CardNote(daftString("kmp.run.zones.$key", mapOf("w" to runPower?.watts, "n" to runPower?.runs, "link" to profile)))
            }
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
    val pace = st.pace
    if (isRun && pace != null) {
        items += daftString("analysis.pace") to "${AnalysisFormatters.formatPaceFromSeconds(pace)} /km"
    } else if (isRun && speed != null && speed > 0.0) {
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

/** A climb's details, as the web app's: its shape, then how it was ridden. */
@Composable
internal fun climbDetailItems(ac: RideAnalysis.AnalysedClimb, isRun: Boolean): List<Pair<String, String>> {
    val c = ac.climb
    val st = ac.stats
    val steepest = c.maxGrade
    val from = daftString("kmp.analysis.climbFrom", mapOf("from" to "${c.startAlt}", "to" to "${c.endAlt}", "km" to AnalysisFormatters.formatOneDec(c.startDistance / 1000.0)))
    return listOf(
        daftString("analysis.category") to (c.category?.let { if (it == "HC") it else daftString("it.cat", mapOf("n" to it)) } ?: daftString("analysis.modeNone")),
        daftString("analysis.length") to AnalysisFormatters.formatKm(c.length.toDouble()),
        daftString("analysis.height") to "${c.gain} m",
        daftString("analysis.gradient") to daftString(
            "kmp.analysis.climbGrade",
            mapOf("avg" to AnalysisFormatters.formatOneDec(c.grade), "max" to (steepest?.let { AnalysisFormatters.formatOneDec(it) } ?: "–")),
        ),
        "VAM" to (ac.vam?.let { "$it m/h" } ?: "–"),
    ) + (if (st?.avgPower != null) listOf("W/kg" to (ac.wkg?.let { AnalysisFormatters.formatTwoDec(it) } ?: "–")) else emptyList()) +
        (st?.let { intervalDetailItems(it, null, isWork = false, isRun = isRun, hasPower = it.avgPower != null, planned = false) }.orEmpty()) +
        (daftString("analysis.from") to from)
}

@Composable
internal fun IntervalDetails(items: List<Pair<String, String>>) {
    val colors = DaftThemeTokens.colors
    Column(Modifier.fillMaxWidth().padding(start = 24.dp, top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
                pair.forEach { (label, value) ->
                    val term = rememberTerm(label)
                    Column(Modifier.weight(1f).explains(term)) {
                        DaftTermLabel(label, term, DaftNumericStyles.label(DaftThemeTokens.labelFont), colors.muted, maxLines = 1)
                        Text(value, style = DaftNumericStyles.value(DaftThemeTokens.labelFont), color = colors.ink)
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

private fun signedPct(now: Int?, fresh: Int?): String {
    if (now == null || fresh == null || fresh <= 0) return ""
    val c = ((now.toDouble() / fresh - 1.0) * 100.0).roundToInt()
    return when {
        c > 0 -> "+$c %"
        c < 0 -> "−${-c} %"
        else -> "±0 %"
    }
}

/** Durability: best 5 and 20 min after each kJ mark, against the same fresh in this ride. */
@Composable
internal fun DurabilityCard(durability: List<RideAnalysis.DurabilityEntry>) {
    if (durability.isEmpty()) return
    val colors = DaftThemeTokens.colors
    val mono = DaftNumericStyles.value(DaftThemeTokens.labelFont)
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            CardTitle(daftString("analysis.durability"))
            Row(Modifier.fillMaxWidth()) {
                Spacer(Modifier.weight(1.2f))
                Text(daftString("analysis.best5min"), style = MaterialTheme.typography.labelSmall, color = colors.muted, modifier = Modifier.weight(1f))
                Text(daftString("analysis.best20min"), style = MaterialTheme.typography.labelSmall, color = colors.muted, modifier = Modifier.weight(1f))
            }
            durability.forEach { d ->
                HorizontalDivider(color = colors.line)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(daftString("chart.afterKj", mapOf("kj" to "${d.kj}")), style = MaterialTheme.typography.bodySmall, color = colors.ink, modifier = Modifier.weight(1.2f))
                    listOf(d.best5 to d.fresh5, d.best20 to d.fresh20).forEach { (now, fresh) ->
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(now?.let { "$it W" } ?: "–", style = mono, color = colors.ink)
                            Text(signedPct(now, fresh), style = MaterialTheme.typography.labelSmall, color = colors.muted)
                        }
                    }
                }
            }
            CardNote(daftString("rcd.durNote"))
        }
    }
}

@Composable
private fun FactGrid(items: List<Triple<String, Pair<String, String?>, String?>>) {
    items.chunked(2).forEach { row ->
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            row.forEach { (label, value, note) -> Fact(label, value.first, value.second, note, Modifier.weight(1f).fillMaxHeight()) }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

/** A run's pace card: pace, GAP, NGP, rTSS (with a threshold pace), elevation, decoupling, run power. */
@Composable
internal fun RunPaceCard(r: fit.daft.training.analysis.RunAnalysis.RunAnalysisResult, thresholdPower: Int? = null) {
    val items = buildList<Triple<String, Pair<String, String?>, String?>> {
        add(Triple(daftString("analysis.pace"), AnalysisFormatters.formatPaceFromSeconds(r.pace) to "/km",
            daftString("rcr.kmIn", mapOf("km" to AnalysisFormatters.formatTwoDec(r.distance / 1000.0), "time" to AnalysisFormatters.clock(r.movingSeconds)))))
        add(Triple(daftString("analysis.gap"), AnalysisFormatters.formatPaceFromSeconds(r.gapPace) to "/km", daftString("rcr.flat")))
        add(Triple(daftString("analysis.ngp"), AnalysisFormatters.formatPaceFromSeconds(r.ngpPace) to "/km", daftString("rcr.ngp")))
        r.rtss?.let { add(Triple(daftString("analysis.rtss"), AnalysisFormatters.formatOneDec(it) to null, daftString("rcr.intensity", mapOf("n" to AnalysisFormatters.formatTwoDec(r.intensity ?: 0.0))))) }
        if (r.gain > 0 || r.loss > 0) add(Triple(daftString("analysis.elevation"), "+${r.gain} −${r.loss}" to "m", null))
        r.decoupling?.let { add(Triple(daftString("analysis.decoupling"), AnalysisFormatters.formatOneDec(it) to "%", daftString(if (it < 5) "rcr.steadyPace" else "rcr.driftPace"))) }
        r.avgPower?.let { add(Triple(daftString("analysis.power"), "$it" to "W", thresholdPower?.let { t -> daftString("kmp.run.ofThreshold", mapOf("pct" to (it * 100.0 / t).roundToInt())) } ?: daftString("rcr.runPower"))) }
    }
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            CardTitle(daftString("analysis.pace"))
            FactGrid(items)
            if (r.rtss == null) CardNote(daftString("place.thresholdPace", mapOf("link" to daftString("settings.profileThresholds"))))
        }
    }
}

/** Running dynamics, where the watch or strap recorded them. */
@Composable
internal fun RunDynamicsCard(d: fit.daft.training.model.RunningDynamics) {
    fun ok(v: Double?) = v != null && v.isFinite()
    val items = buildList<Triple<String, Pair<String, String?>, String?>> {
        if (ok(d.cadence)) add(Triple(daftString("analysis.cadence"), "${d.cadence!!.roundToInt()}" to "spm", daftString("rcr.spm")))
        if (ok(d.stepLength)) add(Triple(daftString("analysis.stepLength"), AnalysisFormatters.formatTwoDec(d.stepLength!!) to "m", null))
        if (ok(d.stanceTime)) add(Triple(daftString("analysis.groundContact"), "${d.stanceTime!!.roundToInt()}" to "ms", null))
        if (ok(d.stanceTimeBalance)) add(Triple(daftString("analysis.gctBalance"), AnalysisFormatters.formatOneDec(d.stanceTimeBalance!!) to "% L", null))
        if (ok(d.verticalOscillation)) add(Triple(daftString("analysis.verticalOscillation"), AnalysisFormatters.formatOneDec(d.verticalOscillation!!) to "cm", null))
        if (ok(d.verticalRatio)) add(Triple(daftString("analysis.verticalRatio"), AnalysisFormatters.formatOneDec(d.verticalRatio!!) to "%", null))
    }
    if (items.isEmpty()) return
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            CardTitle(daftString("analysis.runningDynamics"))
            FactGrid(items)
            if (items.size == 1) CardNote(daftString("rcr.needDynamics"))
        }
    }
}

/** Splits per km or mile: pace, GAP, heart rate, cadence, gradient and climb; tap one to zoom the chart to it. */
@Composable
internal fun RunSplitsCard(r: fit.daft.training.analysis.RunAnalysis.RunAnalysisResult, onFocus: (Int, Int) -> Unit) {
    val milesFirst = LocalDaftUnits.current == DaftUnits.IMPERIAL
    var mile by rememberSaveable(milesFirst) { mutableStateOf(milesFirst) }
    val splits = if (mile) r.mileSplits else r.splits
    if (r.splits.isEmpty()) return
    val colors = DaftThemeTokens.colors
    val mono = DaftNumericStyles.value(DaftThemeTokens.labelFont)
    val f = if (mile) fit.daft.training.analysis.RunAnalysis.MILE / 1000.0 else 1.0
    val full = if (mile) 1609.0 else 1000.0
    val u = if (mile) "mi" else "km"
    val hr = splits.any { it.avgHr != null }
    val cad = splits.any { it.cadence != null }
    val elev = splits.any { (it.gain ?: 0) != 0 || (it.loss ?: 0) != 0 }
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { CardTitle(daftString("analysis.splits")) }
                fit.daft.ui.designsystem.DaftSlimSwitch(
                    options = listOf(false, true), selected = mile, onSelect = { mile = it },
                    labelOf = { if (it) "mi" else "km" }, contentDescription = daftString("analysis.splitUnit"),
                )
            }
            @Composable
            fun RowScope(cells: List<String>, header: Boolean, modifier: Modifier = Modifier) {
                Row(modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    cells.forEachIndexed { i, c ->
                        Text(
                            c, maxLines = 1,
                            style = if (header) MaterialTheme.typography.labelSmall else mono,
                            color = if (header || i == 0) colors.muted else colors.ink,
                            modifier = Modifier.weight(if (i == 0) 0.7f else 1f),
                        )
                    }
                }
            }
            RowScope(
                buildList {
                    add(u); add("${daftString("analysis.pace")} /$u"); add("${daftString("analysis.gap")} /$u")
                    if (hr) add(daftString("analysis.hr")); if (cad) add("spm")
                    if (elev) { add(daftString("analysis.gradePct")); add("m") }
                },
                header = true,
            )
            splits.forEach { s ->
                HorizontalDivider(color = colors.line)
                RowScope(
                    buildList {
                        add(if (s.distance >= full) "${s.index}" else AnalysisFormatters.formatTwoDec(s.distance / full))
                        add(AnalysisFormatters.formatPaceFromSeconds(s.pace?.let { it * f }))
                        add(AnalysisFormatters.formatPaceFromSeconds(s.gapPace?.let { it * f }))
                        if (hr) add(s.avgHr?.toString() ?: "–")
                        if (cad) add(s.cadence?.let { "${it * 2}" } ?: "–")
                        if (elev) {
                            add(s.grade?.let { (if (it > 0) "+" else "") + AnalysisFormatters.formatOneDec(it) } ?: "–")
                            add("+${s.gain ?: 0} −${s.loss ?: 0}")
                        }
                    },
                    header = false,
                    modifier = if (s.end > s.start) Modifier.clickable { onFocus(s.start, s.end) } else Modifier,
                )
            }
            CardNote(daftString(if (mile) "analysis.splitsTapMile" else "analysis.splitsTapKm"))
        }
    }
}

private fun runDurationLabel(sec: Int): String = when {
    sec < 60 -> "${sec}s"
    sec < 3600 -> "${sec / 60}m"
    else -> "${sec / 3600}h"
}

private fun paceText(speed: Double?): String =
    if (speed == null || !(speed > 0.0)) "–" else AnalysisFormatters.formatPaceFromSeconds(1000.0 / speed)

/** Pace curve: this run's best grade-adjusted pace for each duration against the 90 days before it. */
@Composable
internal fun RunCurveCard(curve: fit.daft.training.analysis.RunCards.PaceCurve?) {
    if (curve == null) return
    val keep = curve.durations.indices.filter { curve.run[it] != null }
    if (keep.isEmpty()) return
    val colors = DaftThemeTokens.colors
    val xs = keep.map { kotlin.math.log10(curve.durations[it].toDouble()) }
    val before = keep.map { curve.before[it]?.speed }
    val series = buildList {
        add(fit.daft.ui.charts.TrendSeries(daftString("analysis.thisRun"), keep.map { curve.run[it]?.let { s -> 1000.0 / s } }, colors.accent, unit = "/km", spanGaps = true))
        if (before.any { it != null }) {
            add(fit.daft.ui.charts.TrendSeries(daftString("analysis.days90Before"), before.map { it?.let { s -> 1000.0 / s } }, colors.muted, unit = "/km", dashed = true, spanGaps = true))
        }
    }
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            CardTitle(daftString("analysis.runPaceCurveTitle"))
            fit.daft.ui.charts.TrendChart(
                keep.map { runDurationLabel(curve.durations[it]) }, series,
                xs = xs,
                xTicks = listOf(15, 30, 60, 300, 1200, 3600, 7200).filter { it >= curve.durations[keep.first()] && it <= curve.durations[keep.last()] }
                    .map { kotlin.math.log10(it.toDouble()) },
                xFormat = { runDurationLabel(kotlin.math.round(10.0.pow(it)).toInt()) },
                yFormat = { AnalysisFormatters.formatPaceFromSeconds(it) },
                invert = true,
            )
            CardNote(daftString("analysis.runPaceCurveNote"))
        }
    }
}

private val GRADE_METRIC_KEY = mapOf(
    "cadence" to "analysis.cadence", "stepLength" to "analysis.stepLength",
    "stanceTime" to "analysis.groundContact", "verticalRatio" to "analysis.verticalRatio",
)

/** Form by gradient: a dynamics metric per gradient band, first half against second. */
@Composable
internal fun RunGradeCard(grade: fit.daft.training.analysis.RunCards.GradeResult?) {
    if (grade == null) return
    val metrics = fit.daft.training.analysis.RunCards.METRICS
    val options = metrics.keys.filter { k -> grade.has[k] == true && grade.bands.count { b -> b.values[k]?.let { it.first != null || it.second != null } == true } >= 2 }
    if (options.isEmpty()) return
    var metric by rememberSaveable { mutableStateOf(options.first()) }
    if (metric !in options) metric = options.first()
    val m = metrics.getValue(metric)
    val colors = DaftThemeTokens.colors
    val bands = grade.bands.filter { b -> b.values[metric]?.let { it.first != null || it.second != null } == true }
    val metricLabels = options.associateWith { daftString(GRADE_METRIC_KEY.getValue(it)) }
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            CardTitle(daftString("analysis.formByGradient"))
            if (options.size > 1) {
                fit.daft.ui.designsystem.DaftSegmentedControl(options, metric, { metric = it }, { metricLabels.getValue(it) }, Modifier.fillMaxWidth())
            }
            fit.daft.ui.charts.TrendChart(
                bands.map { daftString("ri.band.${it.key}") },
                listOf(
                    fit.daft.ui.charts.TrendSeries(daftString("analysis.firstHalf"), bands.map { it.values[metric]?.first }, colors.accent, unit = m.unit, digits = m.digits + 1, spanGaps = true),
                    fit.daft.ui.charts.TrendSeries(daftString("analysis.secondHalf"), bands.map { it.values[metric]?.second }, colors.warn, unit = m.unit, digits = m.digits + 1, dashed = true, spanGaps = true),
                ),
            )
            CardNote(daftString("analysis.runGradeNote"))
        }
    }
}

/** The first third of the moving time against the last: pace per beat, heart rate and form. */
@Composable
internal fun RunThirdsCard(rows: List<fit.daft.training.analysis.RunCards.ThirdsRow>) {
    if (rows.size < 2) return
    val colors = DaftThemeTokens.colors
    val mono = DaftNumericStyles.value(DaftThemeTokens.labelFont)
    val labels = rows.associate { r ->
        r.key to when (r.key) {
            "gap", "hr", "ef" -> daftString("ri.row.${r.key}")
            else -> daftString(GRADE_METRIC_KEY[r.key] ?: r.key)
        }
    }
    fun show(r: fit.daft.training.analysis.RunCards.ThirdsRow, v: Double) = when (r.key) {
        "gap" -> paceText(v)
        "ef" -> AnalysisFormatters.formatTwoDec(v)
        else -> fit.daft.domain.math.jsRoundDecimals(v, fit.daft.training.analysis.RunCards.METRICS[r.key]?.digits ?: 0).let {
            if ((fit.daft.training.analysis.RunCards.METRICS[r.key]?.digits ?: 0) == 0) "${it.roundToInt()}" else "$it"
        }
    }
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            CardTitle(daftString("ri.thirds"))
            Row(Modifier.fillMaxWidth()) {
                Spacer(Modifier.weight(1.4f))
                listOf("ri.first", "ri.last", "ri.change").forEach {
                    Text(daftString(it), style = MaterialTheme.typography.labelSmall, color = colors.muted, modifier = Modifier.weight(1f))
                }
            }
            rows.forEach { r ->
                HorizontalDivider(color = colors.line)
                val worse = if (r.better == "up") r.change < 0 else r.change > 0
                val tone = when {
                    kotlin.math.abs(r.change) < 2 -> colors.ink
                    worse -> colors.warn
                    else -> colors.good
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(labels.getValue(r.key), style = MaterialTheme.typography.bodySmall, color = colors.ink, modifier = Modifier.weight(1.4f))
                    Text(show(r, r.first), style = mono, color = colors.ink, modifier = Modifier.weight(1f))
                    Text(show(r, r.last), style = mono, color = colors.ink, modifier = Modifier.weight(1f))
                    Text((if (r.change > 0) "+" else "") + AnalysisFormatters.formatOneDec(r.change) + " %", style = mono, color = tone, modifier = Modifier.weight(1f))
                }
            }
            CardNote(daftString("ri.thirdsNote"))
        }
    }
}
