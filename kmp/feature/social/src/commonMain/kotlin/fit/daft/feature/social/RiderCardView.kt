package fit.daft.feature.social

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fit.daft.domain.date.LocalDates
import fit.daft.sync.social.CardForm
import fit.daft.sync.social.CardHealth
import fit.daft.sync.social.CardPlanDay
import fit.daft.sync.social.CardPower
import fit.daft.sync.social.CardTotals
import fit.daft.sync.social.CardWeeks
import fit.daft.sync.social.RiderCard
import fit.daft.ui.charts.BarPart
import fit.daft.ui.charts.PeriodBarsChart
import fit.daft.ui.charts.TrendChart
import fit.daft.ui.charts.TrendSeries
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftTone
import fit.daft.ui.designsystem.LocalDaftUnits
import fit.daft.ui.designsystem.grouped
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.tone
import kotlin.math.abs
import kotlin.math.roundToInt

/** A number with its name, on a rider's page. */
private class Figure(val label: String, val value: String, val unit: String = "", val note: String? = null)

@Composable
private fun Figures(figures: List<Figure>, minWidth: Dp = 96.dp) {
    val colors = DaftThemeTokens.colors
    val gap = 6.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fits = ((maxWidth + gap) / (minWidth + gap)).toInt().coerceIn(1, figures.size.coerceAtLeast(1))
        // Four go two by two, not three and one.
        val columns = if (figures.size == 4 && fits == 3) 2 else fits
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            figures.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { f ->
                        Column(Modifier.weight(1f).fillMaxHeight().background(colors.surface2, RoundedCornerShape(DaftThemeTokens.radii.medium)).padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text(f.label, style = DaftNumericStyles.label(DaftThemeTokens.labelFont), color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(f.value, style = DaftNumericStyles.tile(DaftThemeTokens.displayFont).copy(fontSize = DaftNumericStyles.DATE, lineHeight = DaftNumericStyles.DATE * 1.3f), color = colors.ink, maxLines = 1)
                                if (f.unit.isNotEmpty()) Text(f.unit, style = MaterialTheme.typography.bodySmall, color = colors.muted, maxLines = 1, modifier = Modifier.padding(bottom = 2.dp))
                            }
                            f.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.muted) }
                        }
                    }
                }
            }
        }
    }
}

/** Every part of the figures that is there, in the order a coach reads them. */
@Composable
internal fun RiderCardParts(controller: CirclesController, card: RiderCard) {
    card.form?.let { FormPart(controller, it) }
    card.plan?.let { PlanPart(controller, it) }
    card.power?.let { PowerPart(it) }
    card.health?.let { HealthPart(it) }
    card.totals?.let { TotalsPart(it) }
    card.weeks?.let { WeeksPart(controller, it) }
}

@Composable
private fun Part(title: String, aside: String? = null, content: @Composable () -> Unit) = DaftCard {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DaftSectionHeader(title, trailing = aside?.let { { Note(it) } })
        content()
    }
}

@Composable
private fun TotalsPart(t: CardTotals) {
    val units = LocalDaftUnits.current
    fun km(m: Long) = units.ofMeters(m.toDouble()).roundToInt().grouped()
    Part("${t.year}", daftString("kmp.card.overall", mapOf("distance" to "${km(t.overall.m)} ${units.distance}"))) {
        Figures(
            listOf(
                Figure(daftString("kmp.totals.distance"), km(t.thisYear.m), units.distance),
                Figure(daftString("kmp.totals.time"), (t.thisYear.s / 3600.0).roundToInt().grouped(), "h"),
                Figure(daftString("kmp.totals.climbing"), units.ofHeight(t.thisYear.up.toDouble()).roundToInt().grouped(), units.height),
                Figure(daftString("kmp.totals.activities"), t.thisYear.n.grouped()),
            ),
        )
    }
}

@Composable
private fun WeeksPart(controller: CirclesController, w: CardWeeks) {
    Part(daftString("kmp.card.weeks")) {
        PeriodBarsChart(
            labels = w.hours.indices.map { i -> runCatching { controller.dates.short(LocalDates.addDays(w.from, 7 * i)) }.getOrDefault("") },
            bars = w.hours.map { listOf(BarPart(it, DaftThemeTokens.colors.accent, "")) },
            unit = "h",
            digits = 1,
        )
    }
}

internal fun signed(v: Double): String = v.roundToInt().let { if (it > 0) "+$it" else if (it < 0) "−${abs(it)}" else "0" }

@Composable
private fun FormPart(controller: CirclesController, f: CardForm) {
    val colors = DaftThemeTokens.colors
    val fitness = daftString("training.fitness")
    val fatigue = daftString("training.fatigue")
    Part(daftString("training.form")) {
        Figures(
            listOf(
                Figure(fitness, "${f.ctl.roundToInt()}"),
                Figure(fatigue, "${f.atl.roundToInt()}"),
                Figure(daftString("training.form"), signed(f.tsb)),
            ),
        )
        if (f.trend.size > 1) {
            TrendChart(
                labels = f.trend.map { p -> runCatching { controller.dates.short(p.day) }.getOrDefault("") },
                series = listOf(TrendSeries(fitness, f.trend.map { it.ctl }, colors.accent), TrendSeries(fatigue, f.trend.map { it.atl }, colors.danger)),
            )
        }
    }
}

@Composable
private fun PlanPart(controller: CirclesController, plan: List<CardPlanDay>) {
    val colors = DaftThemeTokens.colors
    val done = plan.count { it.status == "done" }
    Part(daftString("kmp.card.thisWeek"), if (plan.isEmpty()) null else daftString("kmp.card.planDone", mapOf("done" to "$done", "n" to "${plan.size}"))) {
        if (plan.isEmpty()) Note(daftString("kmp.card.planNone"))
        plan.forEach { e ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(runCatching { controller.dates.weekday(e.day) }.getOrDefault(""), Modifier.width(36.dp), style = MaterialTheme.typography.bodySmall, color = colors.muted, maxLines = 1)
                Column(Modifier.weight(1f)) {
                    Text(e.name, style = MaterialTheme.typography.bodyMedium, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val load = when {
                        e.doneTss != null && e.tss != null -> daftString("kmp.card.loadOf", mapOf("done" to "${e.doneTss}", "planned" to "${e.tss}"))
                        else -> (e.doneTss ?: e.tss)?.let { "$it TSS" }
                    }
                    if (load != null) Note(load)
                }
                when (e.status) {
                    "done" -> StatusTag(daftString("kmp.card.done"), colors.tone(colors.good))
                    "missed" -> StatusTag(daftString("kmp.card.missed"), colors.tone(colors.warn))
                    else -> StatusTag(daftString("kmp.card.toCome"), DaftTone(colors.surface2, colors.ink))
                }
            }
        }
    }
}

@Composable
internal fun StatusTag(text: String, tone: DaftTone) =
    Text(text, Modifier.background(tone.container, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium, color = tone.content, maxLines = 1)

@Composable
private fun PowerPart(p: CardPower) {
    val units = LocalDaftUnits.current
    Part(daftString("kmp.card.power")) {
        val figures = p.best.map { b ->
            val change = b.before?.let { b.w - it }?.takeIf { it != 0 }
            Figure(
                if (b.sec < 60) "${b.sec} s" else "${b.sec / 60} min", "${b.w}", "W",
                change?.let { daftString("kmp.card.sixWeeks", mapOf("change" to "${signed(it.toDouble())} W")) },
            )
        } + listOfNotNull(
            p.ftp?.let { Figure("FTP", "$it", "W") },
            p.pace?.let { s -> units.ofSecPerKm(s.toDouble()).roundToInt().let { Figure(daftString("kmp.card.thresholdPace"), "${it / 60}:${(it % 60).toString().padStart(2, '0')}", units.pace) } },
        )
        Figures(figures, minWidth = 136.dp)
    }
}

@Composable
private fun HealthPart(h: CardHealth) {
    Part(daftString("kmp.sees.health")) {
        Figures(
            listOfNotNull(
                h.hrv?.let { Figure("HRV", "$it", "ms") },
                h.rhr?.let { Figure(daftString("kmp.card.restHr"), "$it", "bpm") },
                h.sleepS?.let { Figure(daftString("kmp.card.sleep"), "${it / 3600}:${(it % 3600 / 60).toString().padStart(2, '0')}", "h") },
            ),
        )
    }
}
