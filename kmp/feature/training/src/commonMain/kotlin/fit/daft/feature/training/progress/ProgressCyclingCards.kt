package fit.daft.feature.training.progress

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fit.daft.ui.charts.BarPart
import fit.daft.ui.charts.PeriodBarsChart
import fit.daft.ui.charts.TrendChart
import fit.daft.ui.charts.TrendSeries
import fit.daft.ui.charts.shortDay
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import kotlin.math.roundToInt

/** A card's picker: its options as (value, label) pairs. */
internal class Picker(val name: String, val options: List<Pair<String, String>>, val value: String, val onSelect: (String) -> Unit)

/** Capacitor card frame: title row, then the pickers row, the chart, and notes under it. */
@Composable
internal fun ProgressCard(
    title: String,
    pickers: List<Picker> = emptyList(),
    notes: List<String> = emptyList(),
    content: @Composable () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    DaftCard {
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.ink)
        if (pickers.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (p in pickers) {
                    DaftChipSelect(
                        options = p.options.map { it.first },
                        selected = p.value,
                        onSelect = p.onSelect,
                        labelOf = { v -> p.options.firstOrNull { it.first == v }?.second ?: v },
                        contentDescription = p.name,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        content()
        for (n in notes) {
            Spacer(Modifier.height(4.dp))
            Text(n, fontSize = 12.sp, color = colors.muted)
        }
    }
}

@Composable
private fun Empty(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.muted, modifier = Modifier.padding(vertical = 24.dp))
}

@Composable
private fun rememberPick(key: String, default: String) = rememberSaveable(key) { mutableStateOf(default) }

private fun <T> List<T>.lastWeeks(range: String): List<T> = if (range == "12w") takeLast(12) else if (range == "24w") takeLast(24) else this

private fun weekLabels(weeks: List<String>) = weeks.map { shortDay(it) }

@Composable
private fun rangesWeeks(): List<Pair<String, String>> = listOf("12w" to daftString("training.weeks12"), "1y" to daftString("training.year1"))

private fun fmt(v: Double, digits: Int = 0): String = fit.daft.ui.charts.ChartFrame.format(v, digits)

/** The cycling cards, in Capacitor's order for the Cycling topic. */
@Composable
internal fun CyclingProgressCards(data: CyclingCardsData, onIntent: (ProgressIntent) -> Unit, showVolume: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
        if (showVolume) VolumeCard(data)
        FtpCard(data, onIntent)
        ZonesCard(data)
        ProfileCard(data)
        CpTrendCard(data)
        DurabilityCard(data)
        WeightCard(data)
        EfficiencyCard(data)
        DecouplingCard(data)
        ReadinessPerfCard(data)
        ComplianceCard(data)
    }
}

@Composable
internal fun VolumeCard(data: CyclingCardsData) {
    val colors = DaftThemeTokens.colors
    var metric by rememberPick("vol-metric", "hours")
    var sport by rememberPick("vol-sport", "all")
    var range by rememberPick("vol-range", "12w")
    val rows = data.volume.lastWeeks(range)
    val sportColor = mapOf("cycling" to colors.accent, "running" to colors.good, "other" to colors.muted)
    val sportLabel = mapOf("cycling" to daftString("training.topicCycling"), "running" to daftString("training.topicRunning"), "other" to daftString("training.other"))
    val bars = rows.map { w ->
        if (metric == "kj") return@map listOf(BarPart(w.totals.kj, colors.accent, ""))
        val keys = if (sport == "all") listOf("cycling", "running", "other") else listOf(sport)
        keys.map { k ->
            val part = w.totals.sports[k]
            BarPart(if (metric == "tss") part?.tss ?: 0.0 else part?.hours ?: 0.0, sportColor.getValue(k), if (sport == "all") sportLabel.getValue(k) else "")
        }
    }
    val pickers = buildList {
        if (metric != "kj") add(Picker(daftString("training.sport"), listOf("all" to daftString("training.topicAll")) + sportLabel.toList(), sport) { sport = it })
        add(Picker(daftString("training.weeklyVolume"), listOf("hours" to daftString("training.hours"), "tss" to "TSS", "kj" to "kJ"), metric) { metric = it })
        add(Picker(daftString("kmp.training.range"), rangesWeeks(), range) { range = it })
    }
    ProgressCard(daftString("training.weeklyVolume"), pickers, notes = if (metric == "kj") listOf(daftString("training.volumeKjNote")) else emptyList()) {
        PeriodBarsChart(weekLabels(rows.map { it.week }), bars, unit = when (metric) { "tss" -> "TSS"; "kj" -> "kJ"; else -> "h" }, digits = if (metric == "hours") 1 else 0)
    }
}

@Composable
internal fun FtpCard(data: CyclingCardsData, onIntent: (ProgressIntent) -> Unit) {
    val colors = DaftThemeTokens.colors
    var range by rememberPick("ftp-range", "12w")
    val rows = data.ftpRows.lastWeeks(range)
    val nudge = data.ftpNudge
    val setFtp = data.ftp.roundToInt()
    ProgressCard(
        daftString("training.ftpTrend"),
        listOf(Picker(daftString("kmp.training.range"), rangesWeeks(), range) { range = it }),
        notes = if (nudge == null) listOf(daftString("pc.ftpEstimated", mapOf("ftp" to setFtp))) else emptyList(),
    ) {
        if (rows.none { it.ftp != null }) {
            Empty(daftString("chart.ftpNone"))
        } else {
            TrendChart(
                weekLabels(rows.map { it.week }),
                listOf(
                    TrendSeries(daftString("chart.estimate"), rows.map { it.ftp }, colors.accent, unit = "W"),
                    TrendSeries("FTP", rows.map { data.ftp }, colors.muted, unit = "W", dashed = true),
                ),
            )
        }
        if (nudge != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                Text(daftString("pc.ftpNudge", mapOf("offer" to nudge, "ftp" to setFtp)), fontSize = 12.sp, color = colors.ink, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { onIntent(ProgressIntent.UseFtp(nudge)) }) { Text(daftString("pc.useW", mapOf("w" to nudge))) }
            }
        }
    }
}

@Composable
internal fun ZonesCard(data: CyclingCardsData) {
    val colors = DaftThemeTokens.colors
    val zones = DaftThemeTokens.zones
    var by by rememberPick("zones-by", "week")
    var range by rememberPick("zones-range", "12w")
    val pickers = buildList {
        add(Picker(daftString("analysis.timeInZones"), listOf("week" to daftString("pc.byWeek"), "month" to daftString("pc.byMonth"), "polar" to daftString("pc.threeZones")), by) { by = it })
        if (by == "polar") add(Picker(daftString("kmp.training.range"), rangesWeeks(), range) { range = it })
    }
    val notes = if (by == "polar") listOf(daftString("pc.polarNote")) else emptyList()
    ProgressCard(daftString("analysis.timeInZones"), pickers, notes) {
        if (by == "polar") {
            val rows = data.polarised.lastWeeks(range)
            if (rows.none { it.total > 0 }) { Empty(daftString("kmp.progress.noRides")); return@ProgressCard }
            PeriodBarsChart(
                weekLabels(rows.map { it.week }),
                rows.map { w ->
                    val t = w.total.takeIf { it > 0 } ?: 1.0
                    listOf(
                        BarPart(if (w.total > 0) w.low / t * 100 else 0.0, zones.fillColor(2), daftString("chart.easyZ")),
                        BarPart(if (w.total > 0) w.mid / t * 100 else 0.0, zones.fillColor(4), daftString("chart.middleZ")),
                        BarPart(if (w.total > 0) w.high / t * 100 else 0.0, zones.fillColor(6), daftString("chart.hardZ")),
                    )
                },
                unit = "%",
            )
        } else {
            val rows = if (by == "month") data.zonesMonth else data.zonesWeek
            if (rows.none { r -> r.seconds.any { it > 0 } }) { Empty(daftString("kmp.progress.noRides")); return@ProgressCard }
            PeriodBarsChart(
                rows.map { if (by == "month") monthLabel(it.period) else shortDay(it.period) },
                rows.map { r -> (0 until 7).map { z -> BarPart(r.seconds.getOrElse(z) { 0.0 } / 3600.0, zones.fillColor(z + 1), "Z${z + 1}") } },
                unit = "h",
                digits = 1,
            )
            if (data.intensity != "none") {
                Text(
                    "${daftString("pc.patternLead")} ${daftString("kmp.intensity.${data.intensity}")}",
                    fontSize = 12.sp, color = colors.muted, modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

private fun monthLabel(day: String) = if (day.length >= 7) "${day.substring(5, 7)}/${day.substring(2, 4)}" else day

@Composable
internal fun ProfileCard(data: CyclingCardsData) {
    val colors = DaftThemeTokens.colors
    var table by rememberPick("profile-table", "men")
    val profile = if (table == "women") data.profileWomen else data.profileMen
    val notes = data.weightKg?.let { listOf(daftString("mc.profileNote", mapOf("kg" to fmt(it, 1)))) } ?: emptyList()
    ProgressCard(
        daftString("training.powerProfile"),
        listOf(Picker(daftString("mc.table"), listOf("men" to daftString("mc.men"), "women" to daftString("mc.women")), table) { table = it }),
        notes,
    ) {
        if (profile == null || profile.bars.all { it.watts == null }) { Empty(daftString("mc.noEffort")); return@ProgressCard }
        for (b in profile.bars) {
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(b.label, fontSize = 12.sp, color = colors.muted, modifier = Modifier.width(48.dp))
                Box(Modifier.weight(1f).height(10.dp).background(colors.surface2, RoundedCornerShape(3.dp))) {
                    Box(Modifier.fillMaxWidth(((b.pct ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)).height(10.dp).background(colors.accent, RoundedCornerShape(3.dp)))
                }
                val value = when {
                    b.wkg != null -> "${fmt(b.wkg!!, 2)} W/kg"
                    b.watts != null -> "${b.watts!!.roundToInt()} W"
                    else -> daftString("mc.noEffort")
                }
                Column(Modifier.width(104.dp), horizontalAlignment = Alignment.End) {
                    Text(value, fontSize = 12.sp, color = colors.ink)
                    b.category?.let { Text(daftString("rm.cat.$it"), fontSize = 11.sp, color = colors.muted) }
                }
            }
        }
    }
}

@Composable
internal fun CpTrendCard(data: CyclingCardsData) {
    val colors = DaftThemeTokens.colors
    var range by rememberPick("cp-range", "12w")
    val rows = data.cpTrend.lastWeeks(range)
    ProgressCard(
        daftString("training.cpTrend"),
        listOf(Picker(daftString("kmp.training.range"), rangesWeeks(), range) { range = it }),
        listOf(daftString(if (range == "12w") "mc.trendNote" else "mc.trendYearNote")),
    ) {
        if (rows.none { it.cp != null }) { Empty(daftString("mc.trendEmpty")); return@ProgressCard }
        TrendChart(
            weekLabels(rows.map { it.week }),
            listOf(
                TrendSeries("CP", rows.map { it.cp?.toDouble() }, colors.accent, unit = "W"),
                TrendSeries("W′", rows.map { it.wprime?.let { w -> w / 1000.0 } }, colors.good, unit = "kJ", right = true, digits = 1),
            ),
        )
    }
}

@Composable
internal fun DurabilityCard(data: CyclingCardsData) {
    val colors = DaftThemeTokens.colors
    var sec by rememberPick("dur-sec", "300")
    var range by rememberPick("dur-range", "12w")
    val kjColor = mapOf(1000 to colors.accent, 2000 to colors.good, 3000 to colors.warn)
    val lines = CyclingCardsData.DURABILITY_KJ.mapNotNull { kj ->
        val rows = data.durability["$kj:$sec"].orEmpty().lastWeeks(range)
        if (rows.none { it.pct != null }) null
        else TrendSeries(daftString("chart.afterKj", mapOf("kj" to kj)), rows.map { it.pct }, kjColor.getValue(kj), unit = "%") to rows
    }
    ProgressCard(
        daftString("training.durability"),
        listOf(
            Picker(daftString("training.durability"), listOf("300" to "5 min", "1200" to "20 min"), sec) { sec = it },
            Picker(daftString("kmp.training.range"), rangesWeeks(), range) { range = it },
        ),
        listOf(daftString("ic.durNote", mapOf("a" to "1000", "b" to "2000", "c" to "3000"))),
    ) {
        if (lines.isEmpty()) { Empty(daftString("ic.durEmpty", mapOf("kj" to "1000"))); return@ProgressCard }
        TrendChart(weekLabels(lines.first().second.map { it.week }), lines.map { it.first })
    }
}

@Composable
internal fun WeightCard(data: CyclingCardsData) {
    val colors = DaftThemeTokens.colors
    var range by rememberPick("weight-range", "12w")
    val rows = data.weight.lastWeeks(range)
    val last = data.weight.lastOrNull { it.wkg != null }
    val notes = buildList {
        if (last != null) add(daftString("ic.latest", mapOf("kg" to fmt(last.kg!!, 1), "wkg" to fmt(last.wkg!!, 2), "basis" to last.basis, "power" to last.power)))
        add(daftString("ic.weightNote"))
    }
    ProgressCard(daftString("training.weightWkg"), listOf(Picker(daftString("kmp.training.range"), rangesWeeks(), range) { range = it }), notes) {
        if (rows.none { it.kg != null }) { Empty(daftString("training.weightEmpty")); return@ProgressCard }
        TrendChart(
            weekLabels(rows.map { it.week }),
            listOf(
                TrendSeries(daftString("chart.weight"), rows.map { it.kg }, colors.accent, unit = "kg", digits = 1),
                TrendSeries("W/kg", rows.map { it.wkg }, colors.good, unit = "W/kg", right = true, digits = 2),
            ),
        )
    }
}

@Composable
private fun rangesDays(): List<Pair<String, String>> =
    listOf("3m" to daftString("training.months3"), "1y" to daftString("training.year1"), "all" to daftString("common.all"))

private fun <T> List<T>.since(today: String, range: String, day: (T) -> String): List<T> {
    val days = when (range) { "3m" -> 91; "1y" -> 365; else -> return this }
    val from = fit.daft.domain.date.LocalDates.addDays(today, -days)
    return filter { day(it) >= from }
}

@Composable
private fun RideTrendCard(title: String, list: List<fit.daft.training.analysis.Insights.TrendPoint>, today: String, key: String, unit: String, digits: Int, empty: String, note: String, threshold: Double? = null) {
    val colors = DaftThemeTokens.colors
    var range by rememberPick(key, "1y")
    val rows = list.since(today, range) { it.day }
    ProgressCard(title, listOf(Picker(daftString("kmp.training.range"), rangesDays(), range) { range = it }), listOf(note)) {
        if (rows.isEmpty()) { Empty(empty); return@ProgressCard }
        TrendChart(
            rows.map { shortDay(it.day) },
            listOfNotNull(
                threshold?.let { t -> TrendSeries("$t $unit", rows.map { t }, colors.muted, unit = unit, dashed = true, digits = digits) },
                TrendSeries(daftString("chart.ride"), rows.map { it.value }, colors.accent, unit = unit, digits = digits, dots = true),
                TrendSeries(daftString("chart.days28"), rows.map { it.rolling }, colors.good, unit = unit, digits = digits),
            ),
        )
    }
}

@Composable
internal fun EfficiencyCard(data: CyclingCardsData) = RideTrendCard(
    daftString("training.aerobicEfficiency"), data.efficiency, data.today, "eff-range", "", 2,
    daftString("ic.effEmpty"), daftString("ic.effNote"),
)

@Composable
internal fun DecouplingCard(data: CyclingCardsData) = RideTrendCard(
    daftString("training.aerobicDecoupling"), data.decoupling, data.today, "dec-range", "%", 1,
    daftString("ic.decEmpty"), daftString("ic.decNote"), threshold = 5.0,
)

@Composable
internal fun ReadinessPerfCard(data: CyclingCardsData) {
    val colors = DaftThemeTokens.colors
    var x by rememberPick("rp-x", "hrv")
    val pts = (if (x == "sleep") data.readinessSleep else data.readinessHrv).sortedBy { it.x }
    val what = daftString(if (x == "sleep") "ic.whatSleep" else "ic.whatHrv")
    val notes = buildList {
        add(daftString("ic.rpBase", mapOf("what" to what)))
        if (pts.size in 1..11) add(daftString("ic.soFarMany", mapOf("n" to pts.size)))
        if (pts.size >= 12) {
            val r = fit.daft.training.analysis.Insights.pearson(pts.map { fit.daft.training.analysis.Insights.XYPoint(it.x, it.y) })
            add(daftString("ic.rpStat", mapOf("r" to (r?.let { fmt(it, 2) } ?: "–"), "n" to pts.size, "what" to linkStrength(r))))
        }
    }
    ProgressCard(
        daftString("training.readinessPerformance"),
        listOf(Picker(daftString("training.readinessPerformance"), listOf("hrv" to daftString("training.hrv"), "sleep" to daftString("training.sleep")), x) { x = it }),
        notes,
    ) {
        if (pts.isEmpty()) { Empty(daftString("ic.rpEmpty")); return@ProgressCard }
        val xLabel: (Double) -> String = { v -> if (x == "sleep") "${fmt(v, 1)} h" else "${if (v > 0) "+" else ""}${v.roundToInt()} %" }
        TrendChart(
            pts.map { "${shortDay(it.day)} · ${xLabel(it.x)}" },
            listOf(TrendSeries(daftString("chart.efficiency"), pts.map { it.y }, colors.accent, unit = "%", digits = 1, dots = true)),
            xs = pts.map { it.x },
            xFormat = xLabel,
        )
    }
}

@Composable
internal fun ComplianceCard(data: CyclingCardsData) {
    val colors = DaftThemeTokens.colors
    var metric by rememberPick("cc-metric", "workouts")
    var range by rememberPick("cc-range", "12w")
    val rows = data.compliance.lastWeeks(range)
    val block = data.compliance.takeLast(4)
    val due = block.sumOf { it.done + it.missed }
    ProgressCard(
        daftString("training.planCompliance"),
        listOf(
            Picker(daftString("training.planCompliance"), listOf("workouts" to daftString("ic.workouts"), "load" to daftString("ic.loadPct")), metric) { metric = it },
            Picker(daftString("kmp.training.range"), listOf("12w" to daftString("training.weeks12"), "24w" to daftString("training.weeks24")), range) { range = it },
        ),
        listOf(daftString("ic.ccNote")),
    ) {
        if (rows.none { it.done + it.missed > 0 }) { Empty(daftString("ic.ccEmpty")); return@ProgressCard }
        if (due > 0) {
            val done = block.sumOf { it.done }
            Text("${daftString("training.fourWkDone")}: $done/$due (${(done * 100.0 / due).roundToInt()} %)", fontSize = 12.sp, color = colors.ink)
            Spacer(Modifier.height(4.dp))
        }
        if (metric == "load") {
            PeriodBarsChart(
                weekLabels(rows.map { it.week }),
                rows.map { listOf(BarPart((it.loadPct ?: 0).toDouble(), colors.accent, daftString("ic.loadPct"))) },
                unit = "%",
                line = TrendSeries(daftString("ic.durationPct"), rows.map { it.durationPct?.toDouble() }, colors.good, unit = "%"),
            )
        } else {
            PeriodBarsChart(
                weekLabels(rows.map { it.week }),
                rows.map { listOf(BarPart(it.done.toDouble(), colors.good, daftString("chart.completed")), BarPart(it.missed.toDouble(), colors.warn, daftString("chart.missed"))) },
                unit = "",
            )
        }
    }
}

/** Capacitor's words for a correlation coefficient. */
@Composable
private fun linkStrength(r: Double?): String {
    if (r == null) return daftString("ic.link.none")
    val a = kotlin.math.abs(r)
    val word = daftString("ic.link.${if (a < 0.2) "none" else if (a < 0.4) "weak" else if (a < 0.6) "moderate" else "strong"}")
    if (a < 0.2) return word
    return daftString(if (r > 0) "ic.linkHigher" else "ic.linkLower", mapOf("word" to word))
}
