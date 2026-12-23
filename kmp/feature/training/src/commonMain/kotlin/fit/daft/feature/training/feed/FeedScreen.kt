package fit.daft.feature.training.feed

import fit.daft.ui.designsystem.tone
import fit.daft.ui.designsystem.readableOn
import fit.daft.ui.designsystem.daftGroupShape
import fit.daft.ui.designsystem.daftFocusRing
import fit.daft.ui.designsystem.DaftTone
import fit.daft.ui.designsystem.DaftMetricTile
import fit.daft.ui.designsystem.DaftIconBadge
import fit.daft.ui.designsystem.DaftGroupTitle
import fit.daft.ui.designsystem.DaftGroupGap
import fit.daft.ui.designsystem.DaftDateBadge
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.text.style.TextDecoration
import fit.daft.ui.designsystem.DaftConfirm
import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.training.fit.FitImport
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.training.model.RideSummary
import fit.daft.ui.designsystem.LocalDaftUnits
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.domain.model.Workout
import fit.daft.feature.training.TrainingConverters
import fit.daft.training.history.Progress
import fit.daft.training.history.Readiness
import fit.daft.training.history.RidePreview
import fit.daft.ui.designsystem.DaftFilterChips
import fit.daft.ui.designsystem.DaftMenuItem
import fit.daft.ui.designsystem.DaftOverflowMenu
import fit.daft.ui.designsystem.i18n.DaftLocale
import fit.daft.ui.designsystem.i18n.LocalDaftLocale
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftEmptyState
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.daftPageInsets
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlin.math.roundToInt

/**
 * Who the rider's activities were shared with. [of]: ride id to short audience names with their key;
 * [audiences]: filter key to its label.
 */
class FeedShares(
    val of: Map<String, List<Pair<String, String>>> = emptyMap(),
    val audiences: Map<String, String> = emptyMap(),
    filter: String = "",
    val onFilter: (String) -> Unit = {},
) {
    /** A filter for an audience that is gone shows everything. */
    val filter: String = filter.takeIf { it in audiences || (it == ANY && audiences.isNotEmpty()) }.orEmpty()

    private fun list(s: RideSummary) = (listOf(s.id) + s.mergedIds).flatMap { of[it].orEmpty() }.distinct()
    internal fun with(s: RideSummary): List<String> = list(s).map { it.second }
    internal fun passes(s: RideSummary): Boolean = list(s).any { filter == ANY || it.first == filter }

    companion object {
        const val ANY: String = "any"
    }
}

/**
 * Adaptive Feed screen showing readiness banner, today's planned workout quick-launch,
 * deduplicated activity list with `RidePreview` sparkline/route thumbnails, load source
 * badges, gear tags, hide/unhide/delete actions, and file import trigger.
 */
@Composable
fun FeedScreen(
    state: FeedUiState,
    windowSizeClass: DaftWindowSizeClass,
    onIntent: (FeedIntent) -> Unit,
    onOpenRide: (rideId: String) -> Unit,
    onStartWorkout: (Workout) -> Unit,
    onImportFileRequest: () -> Unit,
    /** Slot before the page title: the app shell puts the photo pill (opens You) here. */
    headerLeading: (@Composable () -> Unit)? = null,
    /** Cards the shell puts first in My feed (Live Now). */
    topContent: (@Composable () -> Unit)? = null,
    /** A Next up row opens its day (in Plan), as Capacitor's day-open event. */
    onOpenDay: ((day: String) -> Unit)? = null,
    /** Who the rider's activities were shared with, and showing only those. */
    shares: FeedShares = FeedShares(),
    /** Settings, where Garmin is connected: health data comes from there. */
    onOpenConnectors: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val rides = if (shares.filter.isEmpty()) state.rides else state.rides.filter { shares.passes(it.summary) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
            .daftPageInsets()
            .padding(spacing.s3),
        verticalArrangement = Arrangement.spacedBy(spacing.s2),
    ) {
        // Header row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                headerLeading?.invoke()
                Text(
                    text = daftString("nav.feed"),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.ink,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.s2), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(
                    onClick = onImportFileRequest,
                ) {
                    Icon(DaftIcons.UploadFile, contentDescription = null, tint = colors.ink, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(daftString("kmp.training.import"), color = colors.ink)
                }
                // Settings now live in You; the header keeps Import plus an overflow for the rarer view options.
                DaftOverflowMenu(
                    contentDescription = daftString("kmp.feed.more"),
                    items = listOf(
                        DaftMenuItem(
                            label = daftString("kmp.feed.showHidden"),
                            icon = if (state.showHidden) DaftIcons.Check else null,
                            onClick = { onIntent(FeedIntent.ToggleShowHidden) },
                        ),
                    ),
                )
            }
        }

        // Status / error banners
        val locale = LocalDaftLocale.current
        val msg = state.importing?.let { (done, total) -> if (total == 1) daftString("tp.readingFile") else daftString("tp.reading", mapOf("done" to done, "total" to total)) }
            ?: state.imported?.let { FitImport.importMessage(it) { key, params -> DaftStrings.t(key, params, locale) } }
            ?: state.errorMessage
        if (msg != null) {
            val isErr = state.errorMessage != null && state.importing == null && state.imported == null
            DaftCard(accentStripeColor = if (isErr) colors.danger else colors.accent) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isErr) colors.danger else colors.ink,
                        modifier = Modifier.weight(1f),
                    )
                    if (state.importing == null) Text(
                        text = daftString("kmp.common.dismiss"),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.accent,
                        modifier = Modifier.clickable { onIntent(FeedIntent.DismissMessage) }.padding(spacing.s1),
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth().wrapContentWidth(Alignment.Start).widthIn(max = DaftThemeTokens.sizes.formMax),
            verticalArrangement = Arrangement.spacedBy(spacing.s2),
        ) {
            topContent?.let { top -> item("top") { top() } }
            // Readiness banner
            state.readiness?.let { verdict ->
                item("readiness") {
                    ReadinessBanner(
                        verdict = verdict,
                        todayWorkout = state.todayPlanned?.workout?.let { TrainingConverters.fromSimpleWorkout(it) },
                        hard = state.todayHard,
                        hasWellness = state.hasWellness,
                        onOpenConnectors = onOpenConnectors,
                        onStartWorkout = onStartWorkout,
                    )
                }
            }

            // Next up, then this week (Capacitor Feed order)
            item("next-up") { NextUpCard(state.nextUp, state.today, onOpenDay) }
            state.week?.let { week -> item("week") { WeekCard(week, state.weekNotes) } }

            // Filter & search bar
            item("filters") {
                Column(verticalArrangement = Arrangement.spacedBy(spacing.s2)) {
                    val sportLabels = mapOf(
                        FeedSportFilter.ALL to daftString("common.all"),
                        FeedSportFilter.CYCLING to daftString("ch.sport.cycling"),
                        FeedSportFilter.RUNNING to daftString("ch.sport.running"),
                        FeedSportFilter.OTHER to daftString("sport.other"),
                    )
                    DaftFilterChips(
                        options = FeedSportFilter.entries,
                        isSelected = { state.sportFilter == it },
                        onToggle = { onIntent(FeedIntent.SetSportFilter(it)) },
                        labelOf = { sportLabels.getValue(it) },
                        multiSelect = false,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = { onIntent(FeedIntent.SetSearchQuery(it)) },
                        placeholder = { Text(daftString("kmp.training.searchActivitiesDateGear"), color = colors.muted) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            item("section-header") {
                Column(verticalArrangement = Arrangement.spacedBy(spacing.s1)) {
                    DaftSectionHeader(title = daftString("kmp.feed.activitiesN", mapOf("n" to "${rides.size}")))
                    if (shares.audiences.isNotEmpty()) {
                        val names = mapOf("" to daftString("feed.allActivities"), FeedShares.ANY to daftString("feed.allShared", mapOf("n" to "${shares.of.size}"))) + shares.audiences
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.s2)) {
                            Text(daftString("feed.sharedFilter"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
                            DaftChipSelect(
                                options = names.keys.toList(),
                                selected = shares.filter,
                                onSelect = shares.onFilter,
                                labelOf = { names[it].orEmpty() },
                                contentDescription = daftString("feed.sharedFilter"),
                            )
                        }
                    }
                }
            }

            if (rides.isEmpty() && state.rides.isNotEmpty()) {
                item("none-shared") { Text(daftString("feed.noneShared"), style = MaterialTheme.typography.bodyMedium, color = colors.muted) }
            } else if (state.rides.isEmpty()) {
                item("empty") {
                    DaftEmptyState(
                        title = daftString("training.emptyTitle"),
                        message = daftString("kmp.training.completeARideOr"),
                        icon = DaftIcons.DirectionsBike,
                        actionLabel = daftString("kmp.training.importActivity"),
                        onAction = onImportFileRequest,
                    )
                }
            } else {
                items(rides, key = { it.summary.id }) { item ->
                    FeedRideCard(
                        item = item,
                        sharedWith = shares.with(item.summary),
                        compact = windowSizeClass == DaftWindowSizeClass.COMPACT,
                        onOpen = { onOpenRide(item.summary.id) },
                        onToggleHide = { onIntent(FeedIntent.HideRide(item.summary.id, !item.isHidden)) },
                        onDelete = { onIntent(FeedIntent.DeleteRide(item)) },
                    )
                }
            }
        }
    }
}

/** Today's readiness: what to do, every reason for it, and what it means for the workout planned today. */
@Composable
private fun ReadinessBanner(
    verdict: Readiness.ReadinessVerdict,
    todayWorkout: Workout?,
    hard: Boolean,
    hasWellness: Boolean,
    onOpenConnectors: (() -> Unit)?,
    onStartWorkout: (Workout) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val (accent, word, advice) = when (verdict.state) {
        "ready" -> Triple(colors.good, "training.ready", "training.adviceReady")
        "rest" -> Triple(colors.danger, "training.rest", "training.adviceRest")
        else -> Triple(colors.warn, "training.takeCare", "training.adviceTakeCare")
    }
    val tone = colors.tone(accent)
    val muted = MaterialTheme.typography.bodySmall.copy(color = tone.content)
    DaftCard(backgroundColor = tone.container) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(daftString("kmp.feed.readiness", mapOf("state" to daftString(word))), style = MaterialTheme.typography.titleLarge, color = readableOn(accent, tone.container))
            Text(
                daftString(advice) + if (verdict.basis == "form") " " + daftString("rd.loadOnly") else "",
                style = MaterialTheme.typography.bodyMedium, color = tone.content,
            )
            verdict.reasons.forEach { r ->
                // French and Dutch write "2e", English "2nd"
                val nth = if (r.key == "rd.hrvNights" && LocalDaftLocale.current != DaftLocale.EN) mapOf("nth" to "${verdict.signals.hrvStreak}e") else emptyMap()
                Text("• " + daftString(r.key, r.params + nth), style = muted)
            }
            if (todayWorkout != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.s2)) {
                    Text(
                        "${daftString("rd.plannedToday")} ${todayWorkout.meta.name}" + (if (hard) " · ${daftString("rd.hard")}" else "") +
                            if (hard && verdict.state != "ready") " · ${daftString("rd.easierOffer")}" else "",
                        style = MaterialTheme.typography.bodySmall, color = tone.content, modifier = Modifier.weight(1f),
                    )
                    val start = daftString("kmp.feed.startWorkout", mapOf("name" to todayWorkout.meta.name))
                    IconButton(onClick = { onStartWorkout(todayWorkout) }) {
                        Icon(DaftIcons.PlayArrow, contentDescription = start, tint = tone.content)
                    }
                }
            }
            if (!hasWellness) {
                val (before, after) = daftString("place.garminHealth").split("{link}").let { it.first() to it.getOrElse(1) { "" } }
                val link = daftString("connectors.title")
                Text(
                    buildAnnotatedString {
                        append(before)
                        if (onOpenConnectors == null) append(link) else {
                            withLink(LinkAnnotation.Clickable("connectors", TextLinkStyles(SpanStyle(color = tone.content, textDecoration = TextDecoration.Underline))) { onOpenConnectors() }) { append(link) }
                        }
                        append(after)
                    },
                    style = muted,
                )
            }
        }
    }
}

/** Where a load comes from, when it isn't from power. */
private val LOAD_TAGS = mapOf(
    "pace" to "load.tagPace", "hr" to "load.tagHr", "rpe" to "load.tagRpe", "estimate" to "load.tagEstimate",
    "garmin" to "load.tagGarmin", "intervals" to "load.tagIntervals",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FeedRideCard(
    item: FeedRideItem,
    sharedWith: List<String>,
    compact: Boolean,
    onOpen: () -> Unit,
    onToggleHide: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val s = item.summary
    val isRun = s.sport.lowercase().contains("run")
    val shape = RoundedCornerShape(DaftThemeTokens.radii.pill)

    DaftCard(
        modifier = Modifier.clickable(onClick = onOpen),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.s2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DaftIconBadge(
                if (isRun) DaftIcons.DirectionsRun else DaftIcons.DirectionsBike,
                tone = if (item.isHidden) DaftTone(colors.surface2, colors.muted) else colors.tone(if (isRun) colors.good else colors.accent),
                contentDescription = s.sport,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = s.name ?: s.sport.replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.titleSmall,
                    color = if (item.isHidden) colors.muted else colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = s.day,
                        style = DaftNumericStyles.value(DaftThemeTokens.labelFont),
                        color = colors.muted,
                    )
                    LOAD_TAGS[item.loadSource]?.let { tag -> Box(
                        modifier = Modifier
                            .background(colors.surface2, shape)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = daftString(tag),
                            style = DaftNumericStyles.label(DaftThemeTokens.labelFont),
                            color = colors.muted,
                        )
                    } }
                    sharedWith.forEach { who ->
                        Text(
                            text = who,
                            style = DaftNumericStyles.label(DaftThemeTokens.labelFont),
                            color = colors.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false).padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                    item.gearLabel?.let { gear ->
                        Text(
                            text = gear,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (!compact && item.preview != null) {
                RidePreviewThumbnail(
                    preview = item.preview,
                    modifier = Modifier.width(180.dp).height(if (item.preview.track.size >= 2) 90.dp else 44.dp),
                )
            }
        }

        if (compact && item.preview != null) {
            Spacer(Modifier.height(spacing.s2))
            RidePreviewThumbnail(
                preview = item.preview,
                modifier = Modifier.fillMaxWidth().height(if (item.preview.track.size >= 2) 90.dp else 44.dp),
            )
        }

        if (s.zoneSeconds.any { it > 0.0 }) {
            Spacer(Modifier.height(spacing.s2))
            ZoneBar(s.zoneSeconds, Modifier.fillMaxWidth().height(8.dp))
        }

        Spacer(Modifier.height(spacing.s2))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(spacing.s3), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                MetricChip(daftString("kmp.feed.time"), TrainingConverters.formatDuration(s.duration.roundToInt()))
                MetricChip("TSS", item.effectiveTss.roundToInt().toString())
                s.distance?.takeIf { it > 0.0 }?.let { d ->
                    MetricChip(daftString("kmp.feed.dist"), "${TrainingConverters.formatOneDec(LocalDaftUnits.current.ofMeters(d))} ${LocalDaftUnits.current.distance}")
                }
                s.kj?.takeIf { it > 0.0 }?.let { kj ->
                    MetricChip(daftString("kmp.feed.work"), "${kj.roundToInt()} kJ")
                }
                s.np?.takeIf { it > 0.0 }?.let { MetricChip("NP", "${it.roundToInt()} W") }
                s.avgHr?.takeIf { it > 0.0 }?.let { MetricChip(daftString("analysis.hr"), "${it.roundToInt()} bpm") }
            }
            DaftOverflowMenu(
                contentDescription = daftString("kmp.feed.rowActions"),
                items = listOf(
                    DaftMenuItem(daftString(if (item.isHidden) "kmp.feed.unhide" else "kmp.feed.hide"), onClick = onToggleHide),
                    DaftMenuItem(
                        daftString("common.delete"), DaftIcons.Delete, destructive = true,
                        confirm = DaftConfirm(
                            title = daftString("kmp.analysis.deleteThisRide"),
                            message = daftString("kmp.analysis.theRideAndIts"),
                            confirmLabel = daftString("common.delete"), dismissLabel = daftString("common.cancel"),
                        ),
                        onClick = onDelete,
                    ),
                ),
            )
        }
    }
}

/** Time in power zones as one stacked bar, like Capacitor's df-zone-bar on activity rows. */
@Composable
internal fun ZoneBar(seconds: List<Double>, modifier: Modifier = Modifier) {
    val c = DaftThemeTokens.colors
    val zones = DaftThemeTokens.zones
    val total = seconds.sumOf { if (it > 0.0) it else 0.0 }
    if (total <= 0.0) return
    Row(modifier.clip(RoundedCornerShape(4.dp)).background(c.surface2)) {
        seconds.forEachIndexed { i, v ->
            if (v > 0.0) {
                Box(Modifier.weight((v / total).toFloat()).fillMaxHeight().background(zones.fillColor((i + 1).coerceAtMost(7))))
            }
        }
    }
}

private fun fmtHours(hours: Double): String =
    if (hours >= 10) hours.roundToInt().toString() else TrainingConverters.formatOneDec(hours)

/** Capacitor week-card: this week so far vs the same days of last week, plus the weekly notes. */
@Composable
internal fun WeekCard(week: Progress.WeekCompare, notes: List<String>) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val c = week.current
    val p = week.previous
    val same = daftString("progress.sameAsLastWeek")
    val vsTemplate = daftString("progress.vsLastWeek", mapOf("delta" to "\u0000"))
    fun delta(now: Double, before: Double, fmt: (Double) -> String = { it.roundToInt().toString() }): Pair<String, Int> {
        val d = now - before
        if (kotlin.math.abs(d) < 0.05) return same to 0
        val diff = (if (d > 0) "+" else "\u2212") + fmt(kotlin.math.abs(d))
        return vsTemplate.replace("\u0000", diff) to (if (d > 0) 1 else -1)
    }
    val stats = listOf(
        Triple(daftString("progress.activities"), c.rides.toString(), delta(c.rides.toDouble(), p.rides.toDouble())),
        Triple(daftString("progress.hours"), fmtHours(c.hours), delta(c.hours, p.hours, ::fmtHours)),
        Triple(daftString("progress.tss"), c.tss.roundToInt().toString(), delta(c.tss, p.tss)),
        Triple(daftString("progress.kj"), c.kj.roundToInt().toString(), delta(c.kj, p.kj)),
    )
    val cyclingNote = daftString("progress.cycling")
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth < 560.dp) 2 else 4
        Column(verticalArrangement = Arrangement.spacedBy(spacing.s2)) {
            DaftGroupTitle(daftString("progress.thisWeek"))
            stats.withIndex().chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(spacing.s2)) {
                    row.forEach { (i, stat) ->
                        val (label, value, d) = stat
                        DaftMetricTile(
                            label = if (i == 3) "$label ($cyclingNote)" else label,
                            value = value,
                            subtext = d.first,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                }
            }
            notes.forEach { n -> Text(n, style = MaterialTheme.typography.bodySmall, color = colors.muted, modifier = Modifier.padding(horizontal = 4.dp)) }
        }
    }
}

/** Capacitor next-up: the next planned workouts and the next goal event. */
@Composable
internal fun NextUpCard(rows: List<FeedNextUp>, today: String, onOpenDay: ((String) -> Unit)? = null) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val todayLabel = daftString("feed.today")
    val workoutLabel = daftString("feed.workout")
    val goalLabel = daftString("feed.goalEvent")
    val dayNames = (1..7).map { daftString("kmp.wd.$it") }
    Column(verticalArrangement = Arrangement.spacedBy(DaftGroupGap)) {
        DaftGroupTitle(daftString("feed.nextUp"))
        if (rows.isEmpty()) DaftCard { Text(daftString("feed.nothingPlanned"), style = MaterialTheme.typography.bodySmall, color = colors.muted) }
        rows.forEachIndexed { i, r ->
            val shape = daftGroupShape(i, rows.size)
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(shape).background(colors.surface)
                    .then(if (onOpenDay != null) Modifier.daftFocusRing(shape).clickable { onOpenDay(r.day) } else Modifier)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(spacing.s3),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val date = remember(r.day) { runCatching { kotlinx.datetime.LocalDate.parse(r.day) }.getOrNull() }
                if (date != null) {
                    // A goal further away than this month says its month instead of its weekday.
                    val far = !r.day.startsWith(today.take(7))
                    DaftDateBadge(
                        top = dayNames[date.dayOfWeek.ordinal],
                        bottom = if (far) "${date.dayOfMonth}/${date.monthNumber}" else "${date.dayOfMonth}",
                        today = r.day == today,
                        tone = if (r.goalPriority != null) colors.tone(colors.warn) else null,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        (r.goalPriority?.let { "$it  " } ?: "") + (r.title ?: workoutLabel),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = listOfNotNull(todayLabel.takeIf { r.day == today }, if (r.goalPriority != null) goalLabel else r.tss?.let { "$it TSS" })
                    if (meta.isNotEmpty()) Text(meta.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = colors.muted)
                }
                if (onOpenDay != null) Icon(DaftIcons.ChevronRight, contentDescription = null, tint = colors.muted, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun MetricChip(label: String, value: String) {
    val colors = DaftThemeTokens.colors
    Column {
        Text(
            text = label,
            style = DaftNumericStyles.label(DaftThemeTokens.labelFont),
            color = colors.muted,
        )
        Text(
            text = value,
            style = DaftNumericStyles.value(DaftThemeTokens.labelFont),
            color = colors.ink,
        )
    }
}

/**
 * A feed card's figure as in the Capacitor app (ride-thumb.js): the route on a true-to-shape map,
 * fitted above its foot, with the power line (else height, else heart rate) laid over the bottom
 * 38 %; without GPS the line alone.
 */
@Composable
internal fun RidePreviewThumbnail(
    preview: RidePreview.RidePreviewData,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
    val plot: Pair<List<Double?>, Color>? = remember(preview) {
        when {
            preview.power.count { it != null } >= 2 -> preview.power.map { it?.toDouble() } to colors.accent
            preview.altitude.count { it != null } >= 2 -> preview.altitude to colors.good
            preview.heartRate.count { it != null } >= 2 -> preview.heartRate.map { it?.toDouble() } to colors.chartHr
            else -> null
        }
    }
    val isAltitude = plot != null && plot.first === preview.altitude
    Canvas(
        modifier = modifier
            .clip(shape)
            .background(colors.surface2),
    ) {
        val hasMap = preview.track.size >= 2
        val footH = if (hasMap) size.height * 0.38f else size.height
        if (hasMap) {
            // Web Mercator, so the route keeps its shape; fitted in the space above the line
            fun mx(lon: Double) = (lon + 180.0) / 360.0
            fun my(lat: Double): Double {
                val r = kotlin.math.sin(lat.coerceIn(-85.0, 85.0) * kotlin.math.PI / 180.0)
                return 0.5 - kotlin.math.ln((1 + r) / (1 - r)) / (4 * kotlin.math.PI)
            }
            val xs = preview.track.map { mx(it.second) }
            val ys = preview.track.map { my(it.first) }
            val minX = xs.min(); val maxX = xs.max(); val minY = ys.min(); val maxY = ys.max()
            val pad = 6.dp.toPx()
            val availW = (size.width - 2 * pad).coerceAtLeast(1f)
            val availH = (size.height - (if (plot != null) footH else 0f) - 2 * pad).coerceAtLeast(1f)
            val scale = minOf(availW / (maxX - minX).coerceAtLeast(1e-9), availH / (maxY - minY).coerceAtLeast(1e-9))
            val ox = pad + (availW - ((maxX - minX) * scale).toFloat()) / 2f
            val oy = pad + (availH - ((maxY - minY) * scale).toFloat()) / 2f
            val path = Path()
            xs.indices.forEach { i ->
                val x = ox + ((xs[i] - minX) * scale).toFloat()
                val y = oy + ((ys[i] - minY) * scale).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color = colors.accent, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        if (plot != null) {
            val (values, color) = plot
            val nums = values.filterNotNull()
            val lo = if (isAltitude) nums.min() else 0.0
            val span = (nums.max() - lo).coerceAtLeast(1.0)
            val top = size.height - footH
            val step = size.width / (values.size - 1).coerceAtLeast(1).toFloat()
            val line = Path()
            val area = Path()
            var started = false
            var lastX = 0f
            values.forEachIndexed { i, v ->
                if (v == null) return@forEachIndexed
                val x = i * step
                val y = top + (1f - ((v - lo) / span).toFloat().coerceIn(0f, 1f)) * (footH - 2f) + 1f
                if (!started) { line.moveTo(x, y); area.moveTo(x, size.height); area.lineTo(x, y); started = true } else { line.lineTo(x, y); area.lineTo(x, y) }
                lastX = x
            }
            if (started) {
                area.lineTo(lastX, size.height); area.close()
                drawPath(area, color.copy(alpha = 0.18f))
                drawPath(line, color, style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        } else if (!hasMap) {
            drawLine(colors.line, Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), 1f)
        }
    }
}
