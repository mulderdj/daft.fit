package fit.daft.feature.training.progress

import fit.daft.ui.designsystem.tone
import fit.daft.ui.designsystem.DaftTone
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import fit.daft.ui.designsystem.rememberTerm
import fit.daft.ui.designsystem.explains
import fit.daft.ui.designsystem.DaftTermLabel
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fit.daft.feature.training.TrainingConverters
import fit.daft.training.history.Progress
import fit.daft.training.history.RiderModel
import fit.daft.ui.charts.CpModelOverlay
import fit.daft.ui.charts.LogTimeAxis
import fit.daft.ui.charts.PowerDurationChart
import fit.daft.ui.charts.PowerDurationPoint
import fit.daft.ui.charts.TrendChart
import fit.daft.ui.charts.TrendSeries
import fit.daft.ui.charts.rememberChartCursorState
import fit.daft.ui.charts.shortDay
import fit.daft.ui.designsystem.DaftFold
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/** Best power per duration of the last weeks against all time or the seasons before this one. */
@Composable
internal fun CurveCard(data: CyclingCardsData, model: RiderModel.CurrentModelResult?) {
    val colors = DaftThemeTokens.colors
    var compare by rememberPick("curve-compare", "all")
    var where by rememberPick("curve-where", "all")
    var picked by rememberPick("curve-unit", "w")
    val weight = data.weightKg?.takeIf { it > 0 }
    val perKg = picked == "wkg" && weight != null
    val curve = data.curves["$compare:$where"]
    val recent = curve?.recent
    val ref = if (compare == "prior") curve?.priorSeason else curve?.allTime
    fun points(set: Progress.CurveSet?) = set?.let { s ->
        curve!!.windows.indices.mapNotNull { i -> (if (perKg) s.wkg[i] else s.watts[i])?.let { PowerDurationPoint(curve.windows[i], it) } }
    }.orEmpty()
    val now = points(recent)
    val before = points(ref)
    val recentLabel = daftString(if (compare == "all") "training.last6Weeks" else "training.last90Days")
    val refLabel = daftString(if (compare == "prior") "training.priorSeason" else "training.allTime")
    val unit = if (perKg) "W/kg" else "W"
    val digits = if (perKg) 2 else 0
    val fit = model?.fitted?.takeIf { it.ok && where == "all" }
    ProgressCard(
        daftString("training.powerCurve"),
        listOfNotNull(
            Picker(daftString("training.compare"), listOf("all" to daftString("training.allTime"), "90d" to daftString("training.days90"), "prior" to daftString("training.priorSeason")), compare) { compare = it },
            if (weight != null) Picker(daftString("training.powerCurve"), listOf("w" to "W", "wkg" to "W/kg"), picked) { picked = it } else null,
            Picker(daftString("training.where"), listOf("all" to daftString("training.allRides"), "outdoor" to daftString("training.outdoor"), "indoor" to daftString("training.indoor")), where) { where = it },
        ),
        when (where) {
            "indoor" -> listOf(daftString("training.curveIndoorNote"))
            "outdoor" -> listOf(daftString("training.curveOutdoorNote"))
            else -> emptyList()
        },
    ) {
        if (now.isEmpty() && before.isEmpty()) { Empty(daftString("rm.noPower")); return@ProgressCard }
        val longest = (now + before).maxOf { it.seconds }.coerceAtLeast(3600)
        val axis = LogTimeAxis(minSec = (now + before).minOf { it.seconds }.toDouble().coerceAtMost(5.0), maxSec = longest.toDouble())
        val cursor = rememberChartCursorState()
        PowerDurationChart(
            rideCurve = now,
            allTimeCurve = before,
            cpModel = fit?.let { CpModelOverlay(it.cp!! / (if (perKg) weight!! else 1.0), it.wprime!! / (if (perKg) weight!! else 1.0)) },
            axis = axis,
            cursorState = cursor,
            primaryLabel = recentLabel,
            referenceLabel = refLabel,
            unit = unit,
            digits = digits,
            modifier = Modifier.fillMaxWidth().height(200.dp),
        )
        // The record under the cursor: how much, on which ride, and how far the two are apart.
        val at = cursor.activeFraction?.let { axis.fractionToTime(it) } ?: return@ProgressCard
        val i = curve!!.windows.indices.filter { recent!!.watts[it] != null || ref?.watts?.get(it) != null }.minByOrNull { abs(ln(curve.windows[it] / at)) } ?: return@ProgressCard
        val sec = curve.windows[i]
        val a = now.firstOrNull { it.seconds == sec }?.watts
        val b = before.firstOrNull { it.seconds == sec }?.watts
        Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Text(curveDuration(sec), fontSize = 13.sp, color = colors.ink)
            Record(recentLabel, a, unit, digits, recent!!.from[i])
            Record(refLabel, b, unit, digits, ref?.from?.get(i))
            if (a != null && b != null && b > 0) {
                val delta = "${signed(a - b, digits)} $unit (${signed((a - b) / b * 100, 1)} %)"
                Text(daftString("chart.vs", mapOf("a" to recentLabel, "b" to refLabel.lowercase(), "delta" to delta)), fontSize = 12.sp, color = colors.muted)
            }
        }
    }
}

@Composable
private fun Record(label: String, value: Double?, unit: String, digits: Int, from: Progress.BestRef?) {
    val where = from?.let { listOfNotNull(shortDay(it.day), it.name).joinToString(" · ") }
    Text(
        "$label: ${value?.let { "${fmt(it, digits)} $unit" } ?: "–"}" + if (where != null) " · $where" else "",
        fontSize = 12.sp, color = DaftThemeTokens.colors.ink,
    )
}

internal fun curveDuration(s: Int): String = when {
    s < 60 -> "$s s"
    s < 3600 -> "${(s / 60.0).roundToInt()} min"
    else -> "${fmt(s / 3600.0, if (s % 3600 == 0) 0 else 1)} h"
}

private fun signed(v: Double, digits: Int = 0): String =
    (if (v > 0) "+" else if (v < 0) "−" else "±") + fmt(abs(v), digits)

private fun kj(joules: Double) = "${fmt(joules / 1000.0, 1)} kJ"

/** CP and W′ from the best efforts of 90 days, and whether W′bal uses them. */
@Composable
internal fun ModelCard(state: ProgressUiState, onIntent: (ProgressIntent) -> Unit, onRideTest: (() -> Unit)?) {
    val colors = DaftThemeTokens.colors
    var view by rememberPick("model-view", "now")
    val settings = state.modelSettings
    ProgressCard(
        daftString("training.cpWprime"),
        listOfNotNull(
            Picker(daftString("mc.view"), listOf("now" to daftString("mc.now"), "trend" to daftString("mc.trend")), view) { view = it },
            if (view == "now") {
                Picker(daftString("mc.useModel"), listOf("ask" to daftString("mc.askMe"), "auto" to daftString("mc.auto")), settings.mode) {
                    onIntent(ProgressIntent.SetModel(settings.copy(mode = it)))
                }
            } else null,
        ),
        listOf(daftString(if (view == "now") "mc.ftpUntouched" else "mc.trendNote")),
    ) {
        if (view == "trend") {
            val rows = state.cycling.cpTrend.takeLast(24)
            CpTrendLines(rows, null)
            val fitted = rows.filter { it.cp != null && it.wprime != null }
            if (fitted.size >= 2) {
                val first = fitted.first()
                val last = fitted.last()
                Small(daftString("mc.since", mapOf(
                    "day" to shortDay(first.week),
                    "cp" to "${signed((last.cp!! - first.cp!!).toDouble())} W",
                    "wp" to "${signed((last.wprime!! - first.wprime!!) / 1000.0, 1)} kJ",
                )))
            }
            return@ProgressCard
        }
        val m = state.riderModel ?: run { Empty(daftString("mc.working")); return@ProgressCard }
        val fit = m.fitted
        if (fit.ok) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Fact("CP", "${fit.cp} W")
                Fact("W′", kj(fit.wprime!!.toDouble()))
                Fact(daftString("training.fit"), "R² ${fmt(fit.r2 ?: 0.0, 3)}", daftString("mc.fitTitle"))
            }
            val ftp = state.cycling.ftp
            if (ftp > 0) Small(daftString("mc.ofFtp", mapOf("pct" to (fit.cp!! / ftp * 100).roundToInt(), "ftp" to ftp.roundToInt())), ink = true)
            DaftFold(daftString("mc.fromBest")) {
                for (p in fit.points) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(curveDuration(p.seconds), Modifier.width(56.dp), fontSize = 12.sp, color = colors.muted)
                        Text("${p.watts.roundToInt()} W", Modifier.width(56.dp), fontSize = 12.sp, color = colors.ink)
                        Text("${p.name ?: daftString("mc.ride")} · ${shortDay(p.day)}", fontSize = 12.sp, color = colors.muted)
                    }
                }
            }
        } else {
            val why = fit.whyKey?.let { daftString(it, fit.whyParams) } ?: fit.missing.orEmpty()
            Small(daftString("mc.notEnough", mapOf("what" to why)), ink = true)
            Small(daftString("mc.oneSession"))
            if (onRideTest != null) FilledTonalButton(onClick = onRideTest) { Text(daftString("mc.rideTest")) }
        }
        if (m.offer) {
            Small(daftString("mc.suggest", mapOf("cp" to fit.cp, "wp" to kj(fit.wprime!!.toDouble()))), ink = true)
            FilledTonalButton(onClick = {
                onIntent(ProgressIntent.SetModel(settings.copy(use = RiderModel.CpParams(fit.cp!!.toDouble(), fit.wprime!!.toDouble()))))
            }) { Text(daftString("mc.useWbal")) }
        }
        val values = mapOf("cp" to m.effective.cp.roundToInt(), "wp" to kj(m.effective.wprime))
        if (m.source == "manual") {
            Small(daftString("mc.usesFtp", values) + if (settings.mode == "auto") " ${daftString("mc.takesOver")}" else "")
        } else {
            Small(daftString("mc.usesModel", values))
            if (settings.mode == "ask") {
                FilledTonalButton(onClick = { onIntent(ProgressIntent.SetModel(settings.copy(use = null))) }) { Text(daftString("mc.backToMine")) }
            }
        }
        if (state.thresholdEntries.isNotEmpty()) DaftFold(daftString("kmp.training.thresholdHistory")) {
            for (entry in state.thresholdEntries.takeLast(6).reversed()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(entry.day, style = DaftNumericStyles.value(DaftThemeTokens.labelFont), color = colors.muted)
                    Text(
                        listOfNotNull(entry.ftp?.let { "FTP $it W" }, entry.runningPace?.let { TrainingConverters.formatPace(it) }).joinToString(" · ").ifEmpty { "–" },
                        style = DaftNumericStyles.value(DaftThemeTokens.labelFont), color = colors.ink,
                    )
                }
            }
        }
    }
}

@Composable
private fun Small(text: String, ink: Boolean = false) =
    Text(text, Modifier.padding(vertical = 4.dp), fontSize = 12.sp, color = if (ink) DaftThemeTokens.colors.ink else DaftThemeTokens.colors.muted)

/** A number with its name above and, when there is something to compare it with, a line below. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun FlowRowScope.Fact(label: String, value: String, note: String? = null, dot: Color? = null, warn: Boolean = false) {
    val colors = DaftThemeTokens.colors
    val term = rememberTerm(label)
    val tone = if (warn) colors.tone(colors.warn) else DaftTone(colors.surface2, colors.ink)
    val quiet = if (warn) tone.content else colors.muted
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    // As high as the highest one in its row.
    Column(Modifier.widthIn(min = 88.dp, max = 200.dp).fillMaxRowHeight().clip(shape).background(tone.container).explains(term).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            // The colour of its line in the chart.
            if (dot != null) Box(Modifier.size(8.dp).background(dot, CircleShape))
            DaftTermLabel(label, term, DaftNumericStyles.label(DaftThemeTokens.labelFont), quiet)
        }
        Text(value, style = DaftNumericStyles.tile(DaftThemeTokens.displayFont).copy(fontSize = 26.sp, lineHeight = 30.sp), color = tone.content)
        if (note != null) Text(note, style = MaterialTheme.typography.labelSmall, color = quiet)
    }
}

@Composable
internal fun CpTrendCard(data: CyclingCardsData) {
    var range by rememberPick("cp-range", "24w")
    var picked by rememberPick("cp-unit", "w")
    val weight = data.weightKg?.takeIf { it > 0 }
    val perKg = weight.takeIf { picked == "wkg" }
    val change = RiderModel.cpChange(data.cpTrend)
    ProgressCard(
        daftString("training.cpTrend"),
        listOfNotNull(
            if (weight != null) Picker(daftString("training.cpTrend"), listOf("w" to "W", "wkg" to "W/kg"), picked) { picked = it } else null,
            Picker(
                daftString("kmp.training.range"),
                listOf("12w" to daftString("training.weeks12"), "24w" to daftString("training.weeks24"), "1y" to daftString("training.year1")), range,
            ) { range = it },
        ),
        listOf(
            if (change == null) daftString("mc.change6None") else {
                val base = change.cp - change.dCp
                val pct = if (base > 0) change.dCp * 100.0 / base else 0.0
                val cp = if (perKg != null) "${signed(change.dCp / perKg, 2)} W/kg" else "${signed(change.dCp.toDouble())} W"
                daftString("mc.change6", mapOf("cp" to "$cp (${signed(pct, 1)} %)", "wp" to "${signed(change.dWprime / 1000.0, 1)} kJ"))
            },
            daftString("mc.trendYearNote"),
        ),
    ) { CpTrendLines(data.cpTrend.lastWeeks(range), perKg) }
}

@Composable
private fun CpTrendLines(rows: List<RiderModel.CpTrendPoint>, perKg: Double?) {
    val colors = DaftThemeTokens.colors
    if (rows.none { it.cp != null }) { Empty(daftString("mc.trendEmpty")); return }
    TrendChart(
        weekLabels(rows.map { it.week }),
        listOf(
            TrendSeries("CP", rows.map { r -> r.cp?.let { it / (perKg ?: 1.0) } }, colors.accent, unit = if (perKg != null) "W/kg" else "W", digits = if (perKg != null) 2 else 0),
            TrendSeries("W′", rows.map { it.wprime?.let { w -> w / 1000.0 } }, colors.good, unit = "kJ", right = true, digits = 1),
        ),
    )
    Spacer(Modifier.height(2.dp))
}
