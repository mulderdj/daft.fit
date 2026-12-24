package fit.daft.feature.training.progress

import androidx.compose.ui.draw.clip
import fit.daft.ui.designsystem.rememberTerm
import fit.daft.ui.designsystem.explains
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fit.daft.domain.date.LocalDates
import fit.daft.training.history.RunningProgress
import fit.daft.ui.charts.BarPart
import fit.daft.ui.charts.ChartFrame
import fit.daft.ui.charts.PeriodBarsChart
import fit.daft.ui.charts.TrendChart
import fit.daft.ui.charts.TrendSeries
import fit.daft.ui.charts.shortDay
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

private fun pace(secPerKm: Double): String {
    val s = secPerKm.roundToInt().coerceAtLeast(0)
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

private fun paceOf(speed: Double?): Double? = speed?.takeIf { it > 0 }?.let { 1000.0 / it }

@Composable
private fun pick(key: String, default: String) = rememberSaveable(key) { mutableStateOf(default) }

@Composable
private fun rangesYear(): List<Pair<String, String>> =
    listOf("3m" to daftString("training.months3"), "1y" to daftString("training.year1"), "all" to daftString("common.all"))

private fun <T> List<T>.since(today: String, range: String, day: (T) -> String): List<T> {
    val days = when (range) { "12w" -> 84; "3m" -> 91; "1y" -> 365; else -> return this }
    val from = LocalDates.addDays(today, -days)
    return filter { day(it) >= from }
}

@Composable
internal fun RunningCard(data: RunningCardsData, onIntent: (ProgressIntent) -> Unit = {}) {
    val colors = DaftThemeTokens.colors
    var metric by pick("run-metric", "km")
    var range by pick("run-range", "12w")
    val rows = if (range == "12w") data.weekly.takeLast(12) else data.weekly
    ProgressCard(
        daftString("training.running"),
        listOf(
            Picker(daftString("training.running"), listOf("km" to "km", "hours" to daftString("training.hours")), metric) { metric = it },
            Picker(daftString("kmp.training.range"), listOf("12w" to daftString("training.weeks12"), "1y" to daftString("training.year1")), range) { range = it },
        ),
    ) {
        if (rows.none { it.runs > 0 }) { Empty(daftString("training.runningEmpty")); return@ProgressCard }
        PeriodBarsChart(
            rows.map { shortDay(it.week) },
            rows.map { listOf(BarPart(if (metric == "km") it.km else it.hours, colors.accent, "")) },
            unit = if (metric == "km") "km" else "h",
            digits = 1,
        )
        val best = data.bestRuns.filter { it.ever != null }
        if (best.isNotEmpty()) {
            BestRunsTable(best)
            Text(daftString("training.runningBestNote"), fontSize = 12.sp, color = colors.muted, modifier = Modifier.padding(top = 4.dp))
        }
        val set = data.thresholdPace
        val offer = data.paceOffer
        if (offer != null) {
            val inUse = if (set != null) daftString("rc.set", mapOf("pace" to pace(set))) else daftString("rc.noneSet")
            val offered = pace(offer.pace.toDouble())
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                Text(
                    daftString("rc.nudge", mapOf("term" to daftString("rc.term"), "pace" to offered, "set" to inUse, "n" to offer.runs)),
                    fontSize = 12.sp, color = colors.ink, modifier = Modifier.weight(1f).explains(rememberTerm("threshold pace")),
                )
                FilledTonalButton(onClick = { onIntent(ProgressIntent.UseThresholdPace(offer.pace)) }) { Text("${daftString("common.use")} $offered") }
            }
        } else {
            val text = if (set != null) {
                daftString("rc.paceIs", mapOf("term" to daftString("term.thresholdPace.title"), "pace" to pace(set)))
            } else {
                daftString("place.thresholdPace", mapOf("link" to daftString("settings.profileThresholds")))
            }
            Text(text, fontSize = 12.sp, color = colors.muted, modifier = Modifier.padding(top = 6.dp).explains(rememberTerm("threshold pace")))
        }
    }
}

/** The fastest time per distance: in the last 90 days with its pace, and ever with its day. */
@Composable
private fun BestRunsTable(rows: List<RunningProgress.BestRunRow>) {
    val colors = DaftThemeTokens.colors
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("", modifier = Modifier.weight(0.8f))
            Text(daftString("training.days90"), fontSize = 12.sp, color = colors.muted, modifier = Modifier.weight(1.3f))
            Text(daftString("training.best"), fontSize = 12.sp, color = colors.muted, modifier = Modifier.weight(1.3f))
        }
        for (b in rows) {
            val ever = b.ever ?: continue
            HorizontalDivider(color = colors.line)
            val recent = b.recent
            Row(
                Modifier.fillMaxWidth().padding(vertical = 6.dp).semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(if (b.metres == 21097) daftString("rp.half") else b.label, fontSize = 13.sp, color = colors.ink, modifier = Modifier.weight(0.8f))
                Text(
                    if (recent == null) "–" else "${ChartFrame.exactClock(recent.seconds)}  ${pace(recent.seconds / b.metres * 1000)} /km",
                    fontSize = 13.sp, color = colors.ink, modifier = Modifier.weight(1.3f),
                )
                Text("${ChartFrame.exactClock(ever.seconds)}  ${shortDay(ever.day)}", fontSize = 13.sp, color = colors.ink, modifier = Modifier.weight(1.3f))
            }
        }
    }
}

@Composable
internal fun RunFitnessCard(data: RunningCardsData) {
    val colors = DaftThemeTokens.colors
    var metric by pick("rf-metric", "vdot")
    var range by pick("rf-range", "1y")
    ProgressCard(
        daftString("training.runningFitness"),
        listOf(
            Picker(daftString("training.runningFitness"), listOf("vdot" to "VDOT", "cs" to daftString("rp.csLabel")), metric) { metric = it },
            Picker(daftString("kmp.training.range"), rangesYear(), range) { range = it },
        ),
        if (metric == "cs") listOf(daftString("rp.csWeekly")) else vdotNotes(data),
    ) {
        if (metric == "cs") {
            val rows = data.csTrend.since(data.today, range) { it.week }
            if (rows.none { it.pace != null }) { Empty(daftString("rp.csNeeds")); return@ProgressCard }
            TrendChart(
                rows.map { shortDay(it.week) },
                listOf(TrendSeries(daftString("rp.csLabel"), rows.map { it.pace?.toDouble() }, colors.accent, unit = "/km", spanGaps = true)),
                yFormat = ::pace, invert = true,
            )
        } else {
            val rows = data.vdot?.points.orEmpty().since(data.today, range) { it.week }
            if (rows.none { it.vdot != null }) {
                Empty(daftString("rp.fitEmpty"))
            } else {
                TrendChart(
                    rows.map { shortDay(it.week) },
                    listOf(
                        TrendSeries("VDOT", rows.map { it.vdot }, colors.accent, digits = 1, spanGaps = true),
                        TrendSeries(daftString("rp.bestEffort"), rows.map { it.effort?.vdot }, colors.muted, digits = 1, dots = true),
                    ),
                )
            }
            if (data.predictions.isNotEmpty()) RacePredictions(data.predictions)
        }
    }
}

/** Predicted time and pace per race distance, and how far the training covers it. */
@Composable
private fun RacePredictions(rows: List<RunningProgress.PredictionRow>) {
    val colors = DaftThemeTokens.colors
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("", modifier = Modifier.weight(1f))
            Text(daftString("rp.prediction"), fontSize = 12.sp, color = colors.muted, modifier = Modifier.weight(1.4f))
            Text(daftString("rp.trained"), fontSize = 12.sp, color = colors.muted, textAlign = TextAlign.End, modifier = Modifier.weight(0.9f))
        }
        for (r in rows) {
            HorizontalDivider(color = colors.line)
            Row(
                Modifier.fillMaxWidth().padding(vertical = 6.dp).semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val label = when (r.metres) { 21_097 -> daftString("rp.half"); 42_195 -> daftString("rp.marathon"); else -> r.label }
                Text(label, fontSize = 13.sp, color = colors.ink, modifier = Modifier.weight(1f))
                FlowRow(Modifier.weight(1.4f), horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(r.seconds?.let { ChartFrame.exactClock(it.toDouble()) } ?: "–", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = colors.ink)
                    r.seconds?.let { Text("${pace(it * 1000.0 / r.metres)} /km", fontSize = 12.sp, color = colors.muted) }
                }
                Text(
                    r.ready?.let { "${(it * 100).roundToInt()} %" } ?: "–",
                    fontSize = 13.sp, color = colors.ink, textAlign = TextAlign.End, modifier = Modifier.weight(0.9f),
                )
            }
        }
    }
}

@Composable
private fun vdotNotes(data: RunningCardsData): List<String> = buildList {
    val vdot = data.latestVdot
    val shape = data.marathonShape
    if (vdot != null && shape != null) {
        add(daftString("rp.shape", mapOf(
            "term" to daftString("term.marathonShape.title"), "pct" to (shape.shape * 100).roundToInt(),
            "km" to ChartFrame.format(shape.weeklyKm, 1), "vdot" to vdot.roundToInt(), "target" to shape.weeklyTarget,
            "long" to (shape.long * 100).roundToInt(), "longTarget" to ChartFrame.format(shape.longTarget, 1),
        )))
    }
    val trend = data.vdot
    trend?.hrMax?.let { hr ->
        val corr = if (trend.factor != 1.0) daftString("rp.corrected", mapOf("pct" to ((trend.factor - 1) * 100).roundToInt())) else ""
        add(daftString("rp.vdotHow", mapOf("term" to "VDOT", "hr" to hr.roundToInt(), "corr" to corr)))
    }
}

private fun durationLabel(sec: Int): String = when {
    sec < 60 -> "$sec s"
    sec < 3600 -> if (sec % 60 == 0) "${sec / 60} min" else "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
    else -> if (sec % 3600 == 0) "${sec / 3600} h" else "${sec / 3600}:${((sec % 3600) / 60).toString().padStart(2, '0')} h"
}

@Composable
internal fun PaceCurveCard(data: RunningCardsData) {
    val colors = DaftThemeTokens.colors
    val curve = data.paceCurve
    val notes = buildList {
        val cs = data.criticalSpeed
        add(
            if (cs != null) daftString("rp.cs", mapOf("term" to daftString("rp.csLabel"), "pace" to pace(cs.pace.toDouble()), "dprime" to cs.dprime))
            else daftString("rp.csNeeds"),
        )
        data.runningCp?.takeIf { it.cp != null && it.wprime != null }?.let {
            add(daftString("rp.runCp", mapOf("cp" to it.cp, "wp" to ChartFrame.format(it.wprime!! / 1000.0, 1), "runs" to it.runs)))
        }
        add(daftString("rp.gapNote"))
    }
    ProgressCard(daftString("training.paceCurve"), notes = notes) {
        if (curve == null || (curve.recent.all { it == null } && curve.allTime.all { it == null })) { Empty(daftString("training.paceCurveEmpty")); return@ProgressCard }
        val secs = curve.durations.toList()
        TrendChart(
            secs.map { durationLabel(it) },
            listOf(
                TrendSeries(daftString("training.allTime"), curve.allTime.map { paceOf(it?.speed) }, colors.muted, unit = "/km", spanGaps = true),
                TrendSeries(daftString("training.last6Weeks"), curve.recent.map { paceOf(it?.speed) }, colors.accent, unit = "/km", spanGaps = true),
            ),
            xTicks = listOf(10, 60, 300, 1200, 3600, 7200).map { log10(it.toDouble()) },
            xs = secs.map { log10(it.toDouble()) },
            xFormat = { durationLabel(10.0.pow(it).roundToInt()) },
            yFormat = ::pace,
            invert = true,
        )
    }
}

@Composable
internal fun RunEfficiencyCard(data: RunningCardsData) {
    val colors = DaftThemeTokens.colors
    var metric by pick("re-metric", "score")
    var range by pick("re-range", "1y")
    ProgressCard(
        daftString("training.runningEfficiency"),
        listOf(
            Picker(daftString("training.runningEfficiency"), listOf("score" to daftString("rp.score"), "ef" to "EF", "decoupling" to daftString("chart.decoupling")), metric) { metric = it },
            Picker(daftString("kmp.training.range"), rangesYear(), range) { range = it },
        ),
        listOf(daftString("rp.note.$metric")),
    ) {
        if (metric == "decoupling") {
            val rows = data.decoupling.since(data.today, range) { it.day }
            if (rows.isEmpty()) { Empty(daftString("rp.effEmpty")); return@ProgressCard }
            TrendChart(
                rows.map { shortDay(it.day) },
                listOf(
                    TrendSeries("5 %", rows.map { 5.0 }, colors.muted, unit = "%", dashed = true),
                    TrendSeries(daftString("rp.run"), rows.map { it.decoupling }, colors.accent, unit = "%", digits = 1, dots = true),
                    TrendSeries(daftString("chart.days28"), rows.map { it.rolling }, colors.good, unit = "%", digits = 1),
                ),
            )
        } else {
            val score = metric == "score"
            val rows = data.efficiency.since(data.today, range) { it.day }.filter { !score || it.score != null }
            if (rows.isEmpty()) { Empty(daftString("rp.effEmpty")); return@ProgressCard }
            TrendChart(
                rows.map { shortDay(it.day) },
                listOfNotNull(
                    if (score) TrendSeries(daftString("rp.usual"), rows.map { 100.0 }, colors.muted, dashed = true) else null,
                    TrendSeries(daftString("rp.run"), rows.map { if (score) it.score else it.ef }, colors.accent, digits = if (score) 0 else 2, dots = true),
                    TrendSeries(daftString("chart.days28"), rows.map { if (score) it.scoreRolling else it.efRolling }, colors.good, digits = if (score) 0 else 2),
                ),
            )
        }
    }
}

@Composable
internal fun RunLoadCard(data: RunningCardsData) {
    val colors = DaftThemeTokens.colors
    var range by pick("rl-range", "3m")
    val rows = data.load.since(data.today, range) { it.day }
    val notes = buildList {
        data.spikes?.runs?.lastOrNull { it.spike }?.let {
            add(daftString("rp.spike", mapOf("day" to shortDay(it.day), "km" to ChartFrame.format(it.km, 1), "pct" to it.pct, "longest" to ChartFrame.format(it.longest, 1))))
        }
        data.spikes?.cap?.let { add(daftString("rp.cap", mapOf("longest" to ChartFrame.format(data.spikes.longest30, 1), "cap" to ChartFrame.format(it, 1)))) }
        data.consistency?.let { c ->
            add(daftString("rp.cons", mapOf(
                "ran" to c.weeksRun, "weeks" to c.weeks, "per" to ChartFrame.format(c.perWeek, 1),
                "streak" to if (c.streak > 1) daftString("rp.streak", mapOf("n" to c.streak)) else "", "brk" to "",
            )))
        }
        add(daftString("rp.loadHow"))
    }
    ProgressCard(daftString("training.runningLoad"), listOf(Picker(daftString("kmp.training.range"), rangesYear(), range) { range = it }), notes) {
        if (rows.none { it.tss > 0 }) { Empty(daftString("rp.loadEmpty")); return@ProgressCard }
        TrendChart(
            rows.map { shortDay(it.day) },
            listOf(
                TrendSeries(daftString("training.fitness"), rows.map { it.ctl }, colors.accent),
                TrendSeries(daftString("training.fatigue"), rows.map { it.atl }, colors.hr),
                TrendSeries(daftString("chart.load"), rows.map { it.tss.takeIf { t -> t > 0 } }, colors.muted, right = true, dots = true),
            ),
            fromZero = true,
        )
    }
}

@Composable
internal fun RunFormCard(data: RunningCardsData) {
    val colors = DaftThemeTokens.colors
    var metric by pick("form-metric", "cadence")
    var range by pick("form-range", "1y")
    val meta = RunningProgress.FORM_METRICS.getValue(metric)
    val trend = data.form[metric]
    val rows = trend?.runs.orEmpty().since(data.today, range) { it.day }
    val notes = buildList {
        val paceText = trend?.pace?.let { "${pace(it.toDouble())} /km" } ?: daftString("rp.median")
        add("${daftString("rp.formHow", mapOf("pace" to paceText, "what" to daftString("rp.opt.$metric").lowercase()))} ${daftString(if (meta.up) "rp.higher" else "rp.lower")}")
    }
    ProgressCard(
        daftString("training.runningForm"),
        listOf(
            Picker(daftString("training.runningForm"), RunningProgress.FORM_METRICS.keys.map { it to daftString("rp.opt.$it") }, metric) { metric = it },
            Picker(daftString("kmp.training.range"), rangesYear(), range) { range = it },
        ),
        notes,
    ) {
        if (rows.isEmpty()) { Empty(daftString("rp.formEmpty")); return@ProgressCard }
        TrendChart(
            rows.map { shortDay(it.day) },
            listOf(
                TrendSeries(daftString("rp.run"), rows.map { it.value }, colors.accent, unit = meta.unit, digits = meta.digits, dots = true),
                TrendSeries(daftString("chart.days28"), rows.map { it.rolling }, colors.good, unit = meta.unit, digits = meta.digits),
            ),
        )
    }
}

private fun pbKeyLabel(key: Int, sport: String): String = if (sport == "run") when (key) {
    1000 -> "1 km"; 1609 -> "1 mi"; 5000 -> "5 km"; 10_000 -> "10 km"; 21_097 -> "21.1 km"; 42_195 -> "42.2 km"
    else -> if (key >= 1000) "${ChartFrame.format(key / 1000.0, 1)} km" else "$key m"
} else durationLabel(key)

private fun pbValue(v: Double, sport: String) = if (sport == "run") ChartFrame.exactClock(v) else "${v.roundToInt()} W"

@Composable
internal fun PersonalBestsCard(data: RunningCardsData) {
    val colors = DaftThemeTokens.colors
    val defaultSport = if (data.pbs["run:all"]?.any == true || data.pbs["ride:all"]?.any != true) "run" else "ride"
    var sport by pick("pb-sport", defaultSport)
    var period by pick("pb-period", "1y")
    var drill by rememberSaveable { mutableStateOf<Int?>(null) }
    val o = data.pbs["$sport:$period"]
    val notes = when {
        drill != null -> listOf(daftString("pb.stepNote"))
        o?.any == true -> listOf(daftString("pb.tap"))
        else -> emptyList()
    }
    ProgressCard(
        daftString("pb.title"),
        listOf(
            Picker(daftString("training.sport"), listOf("run" to daftString("pb.run"), "ride" to daftString("pb.ride")), sport) { sport = it; drill = null },
            Picker(daftString("pb.period"), listOf("90d" to daftString("training.days90"), "1y" to daftString("training.year1"), "all" to daftString("training.allTime")), period) { period = it },
        ),
        notes,
    ) {
        if (o == null || !o.any) { Empty(daftString("pb.empty")); return@ProgressCard }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            for (k in o.keys) {
                val ever = k.ever
                val on = drill == k.key
                Column(
                    Modifier.width(96.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surface2)
                        .then(if (on) Modifier.border(2.dp, colors.accent, RoundedCornerShape(12.dp)) else Modifier)
                        .clickable(enabled = ever != null) { drill = if (on) null else k.key }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text(pbKeyLabel(k.key, sport), fontSize = 12.sp, color = colors.muted)
                    Text(ever?.let { pbValue(it.value, sport) } ?: "–", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = if (k.isNew) colors.accent else colors.ink)
                    ever?.let { Text((if (k.isNew) "★ " else "") + it.day.take(7), fontSize = 12.sp, color = colors.muted) }
                }
            }
        }
        val key = drill?.let { d -> o.keys.firstOrNull { it.key == d } }
        if (key != null && key.progression.isNotEmpty()) {
            Text(daftString("pb.history", mapOf("name" to pbKeyLabel(key.key, sport))), fontSize = 12.sp, color = colors.ink, modifier = Modifier.padding(top = 8.dp))
            val best = key.ever!!.value
            TrendChart(
                key.progression.map { shortDay(it.day) + " " + it.day.take(4) },
                listOf(TrendSeries(daftString("pb.best"), key.progression.map { if (o.lower) best / it.value * 100 else it.value / best * 100 }, colors.accent, unit = "%")),
            )
            FilledTonalButton(onClick = { drill = null }) { Text(daftString("pb.back")) }
        } else {
            val labels = o.keys.map { pbKeyLabel(it.key, sport) }
            TrendChart(
                labels,
                listOf(
                    TrendSeries(daftString("pb.allTimeBest"), o.keys.map { if (it.ever != null) 100.0 else null }, colors.muted, unit = "%", dashed = true),
                    TrendSeries(daftString("pb.periodBest"), o.keys.map { it.periodPct }, colors.accent, unit = "%"),
                ),
            )
        }
    }
}
