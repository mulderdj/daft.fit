package fit.daft.feature.training.totals

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fit.daft.feature.training.plan.DayNames
import fit.daft.feature.training.plan.rememberDayNames
import fit.daft.feature.training.progress.Fact
import fit.daft.feature.training.progress.FactTiles
import fit.daft.training.history.Progress
import fit.daft.training.history.Totals
import fit.daft.training.model.RideSummary
import fit.daft.ui.charts.BarPart
import fit.daft.ui.charts.PeriodBarsChart
import fit.daft.ui.charts.TrendChart
import fit.daft.ui.charts.TrendSeries
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftFilterChips
import fit.daft.ui.designsystem.DaftGroupGap
import fit.daft.ui.designsystem.DaftGroupRow
import fit.daft.ui.designsystem.DaftGroupTitle
import fit.daft.ui.designsystem.DaftIconBadge
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.LocalDaftUnits
import fit.daft.ui.designsystem.daftGroupShape
import fit.daft.ui.designsystem.grouped
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import fit.daft.ui.designsystem.tone
import kotlin.math.abs
import kotlin.math.roundToInt

private const val EARTH_M = 40_075_000.0

/**
 * You > Totals: distance, time, climbing and load of this year, last year or everything on this
 * device, per sport, with the race against last year, the months or years, and the records.
 *
 * @param rides the activities as Progress counts them; null while they load
 */
@Composable
fun TotalsPage(
    rides: List<RideSummary>?,
    today: String,
    onOpenRide: (String) -> Unit,
    onGetOlder: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val units = LocalDaftUnits.current
    val days = rememberDayNames()
    if (rides == null) {
        Text(daftString("kmp.totals.loading"), modifier, color = colors.muted)
        return
    }
    var period by rememberSaveable { mutableStateOf(Totals.Period.THIS_YEAR) }
    var sport by rememberSaveable { mutableStateOf("all") }
    val groups = remember(rides) { rides.map { Progress.sportGroup(it) }.toSet() }
    val v = remember(rides, today, period, sport) { Totals.of(rides, today, period, sport.takeIf { it != "all" }) }
    val overall = period == Totals.Period.OVERALL
    val sportColor = mapOf("cycling" to colors.accent, "running" to colors.good, "other" to colors.muted)
    val sportLabel = mapOf("all" to daftString("common.all"), "cycling" to daftString("ch.sport.cycling"), "running" to daftString("ch.sport.running"), "other" to daftString("sport.other"))
    fun distance(m: Double) = "${units.ofMeters(m).roundToInt().grouped()} ${units.distance}"

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
        val periods = mapOf(
            Totals.Period.THIS_YEAR to daftString("kmp.totals.thisYear"),
            Totals.Period.LAST_YEAR to daftString("kmp.totals.lastYear"),
            Totals.Period.OVERALL to daftString("kmp.totals.overall"),
        )
        DaftSegmentedControl(Totals.Period.entries, period, { period = it }, { periods.getValue(it) }, Modifier.fillMaxWidth())
        if (groups.size > 1) {
            DaftFilterChips(
                options = listOf("all") + Progress.SPORT_GROUPS.filter { it in groups },
                isSelected = { sport == it }, onToggle = { sport = it }, labelOf = { sportLabel.getValue(it) }, multiSelect = false, modifier = Modifier.fillMaxWidth(),
            )
        }

        val tone = colors.tone(colors.accent)
        Column(Modifier.fillMaxWidth().background(tone.container, RoundedCornerShape(DaftThemeTokens.radii.card)).padding(DaftThemeTokens.spacing.s4)) {
            Text(daftString("kmp.totals.distance"), style = MaterialTheme.typography.titleSmall, color = tone.content)
            Text(distance(v.sum.meters), style = DaftNumericStyles.hero(DaftThemeTokens.displayFont).copy(fontSize = 44.sp, lineHeight = 50.sp), color = tone.content, maxLines = 1)
            val compare = when (period) {
                Totals.Period.THIS_YEAR -> v.before?.let { b ->
                    daftString(if (v.sum.meters >= b) "kmp.totals.moreThanLast" else "kmp.totals.lessThanLast", mapOf("distance" to distance(abs(v.sum.meters - b))))
                }
                Totals.Period.LAST_YEAR -> daftString("kmp.totals.perWeek", mapOf("distance" to distance(v.sum.meters / 52)))
                Totals.Period.OVERALL -> (v.sum.meters / EARTH_M).let { e ->
                    if (e >= 1) daftString("kmp.totals.earthTimes", mapOf("n" to "${(e * 10).toInt() / 10}.${(e * 10).toInt() % 10}"))
                    else daftString("kmp.totals.earthPart", mapOf("n" to "${(e * 100).toInt()}"))
                }
            }.takeIf { v.sum.meters > 0 || period == Totals.Period.THIS_YEAR }
            if (compare != null) Text(compare, style = MaterialTheme.typography.bodyMedium, color = tone.content)
            val span = when (period) {
                Totals.Period.THIS_YEAR -> daftString("kmp.totals.soFar")
                Totals.Period.LAST_YEAR -> daftString("kmp.totals.allOf", mapOf("year" to "${v.year}"))
                Totals.Period.OVERALL -> v.since?.let { daftString("kmp.totals.since", mapOf("month" to days.monthYear(it))) }
            }
            if (span != null) Text(span, style = MaterialTheme.typography.bodySmall, color = tone.content)
        }

        FactTiles(
            listOf(
                Fact(daftString("kmp.totals.activities"), v.sum.count.grouped()),
                Fact(daftString("kmp.totals.time"), "${(v.sum.seconds / 3600).roundToInt().grouped()} h"),
                Fact(daftString("kmp.totals.climbing"), "${units.ofHeight(v.sum.climb).roundToInt().grouped()} ${units.height}"),
                Fact(daftString("kmp.totals.load"), "${v.sum.load.roundToInt().grouped()} TSS"),
            ),
        )

        v.race?.let { race ->
            DaftCard {
                DaftSectionHeader(daftString("kmp.totals.race"))
                TrendChart(
                    labels = race.days.map { days.short(it) },
                    series = listOf(
                        TrendSeries("${v.year}", race.now.map { m -> m?.let(units::ofMeters) }, colors.accent, unit = units.distance),
                        TrendSeries("${v.year - 1}", race.before.map { m -> m?.let(units::ofMeters) }, colors.muted, unit = units.distance, dashed = true),
                    ),
                    fromZero = true,
                )
            }
        }

        if (v.sum.meters > 0) {
            DaftCard {
                DaftSectionHeader(daftString(if (overall) "kmp.totals.byYear" else "kmp.totals.byMonth"))
                PeriodBarsChart(
                    labels = v.bars.map { if (overall) it.key else days.monthShort("${it.key}-01") },
                    bars = v.bars.map { b ->
                        Progress.SPORT_GROUPS.filter { (b.meters[it] ?: 0.0) > 0 }.map { g -> BarPart(units.ofMeters(b.meters.getValue(g)), sportColor.getValue(g), sportLabel.getValue(g)) }
                    },
                    unit = units.distance,
                )
            }
        }

        if (!v.records.isEmpty) Records(v.records, days, ::distance, { "${units.ofHeight(it).roundToInt().grouped()} ${units.height}" }, onOpenRide)

        if (overall) DaftGroupRow(daftString("kmp.totals.older"), daftString("kmp.totals.olderHint"), DaftIcons.Download, 0, 1, onClick = onGetOlder)
    }
}

/** "31 Dec" of a `MM-dd`. */
private fun DayNames.short(monthDay: String): String = "2000-$monthDay".let { "${DayNames.dayOfMonth(it)} ${monthShort(it)}" }

private class Record(val title: String, val hint: String, val value: String, val icon: ImageVector, val rideId: String?)

@Composable
private fun Records(r: Totals.Records, days: DayNames, distance: (Double) -> String, height: (Double) -> String, onOpenRide: (String) -> Unit) {
    val colors = DaftThemeTokens.colors
    fun hint(s: RideSummary) = listOfNotNull(s.name?.takeIf { it.isNotBlank() }, days.dayLong(s.day)).joinToString(" · ")
    val rows = listOfNotNull(
        r.longestRide?.let { Record(daftString("kmp.totals.longestRide"), hint(it), distance(it.distance ?: 0.0), DaftIcons.DirectionsBike, it.id) },
        r.longestRun?.let { Record(daftString("kmp.totals.longestRun"), hint(it), distance(it.distance ?: 0.0), DaftIcons.DirectionsRun, it.id) },
        r.mostClimbing?.let { Record(daftString("kmp.totals.mostClimbing"), hint(it), height(it.elevationGain ?: 0.0), DaftIcons.TrendingUp, it.id) },
        r.biggestWeek?.let { (monday, sum) -> Record(daftString("kmp.totals.biggestWeek"), days.week(monday), distance(sum.meters), DaftIcons.CalendarMonth, null) },
    )
    Column(verticalArrangement = Arrangement.spacedBy(DaftGroupGap)) {
        DaftGroupTitle(daftString("kmp.totals.records"))
        rows.forEachIndexed { i, x ->
            val shape = daftGroupShape(i, rows.size)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 68.dp).clip(shape).background(colors.surface)
                    .then(if (x.rideId != null) Modifier.clickable(role = Role.Button) { onOpenRide(x.rideId) } else Modifier)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DaftIconBadge(x.icon)
                Column(Modifier.weight(1f)) {
                    Text(x.title, style = MaterialTheme.typography.titleSmall, color = colors.ink)
                    Text(x.hint, style = MaterialTheme.typography.bodySmall, color = colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Text(x.value, style = DaftNumericStyles.tile(DaftThemeTokens.displayFont).copy(fontSize = DaftNumericStyles.DATE, lineHeight = DaftNumericStyles.DATE), color = colors.ink, maxLines = 1)
            }
        }
    }
}
