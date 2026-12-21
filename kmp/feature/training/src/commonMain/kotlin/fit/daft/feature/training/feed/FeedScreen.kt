package fit.daft.feature.training.feed

import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import fit.daft.training.history.Readiness
import fit.daft.training.history.RidePreview
import fit.daft.ui.designsystem.DaftFilterChips
import fit.daft.ui.designsystem.DaftMenuItem
import fit.daft.ui.designsystem.DaftOverflowMenu
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftEmptyState
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftPillToggle
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlin.math.roundToInt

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
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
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
                OutlinedButton(
                    onClick = onImportFileRequest,
                    shape = shape,
                    border = BorderStroke(1.dp, colors.borderControl),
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
        val msg = state.importStatusMessage ?: state.errorMessage
        if (msg != null) {
            val isErr = state.errorMessage != null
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
                    Text(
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
                        onStartWorkout = onStartWorkout,
                    )
                }
            }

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
                DaftSectionHeader(title = daftString("kmp.feed.activitiesN", mapOf("n" to "${state.rides.size}")))
            }

            if (state.rides.isEmpty()) {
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
                items(state.rides, key = { it.summary.id }) { item ->
                    FeedRideCard(
                        item = item,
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

@Composable
private fun ReadinessBanner(
    verdict: Readiness.ReadinessVerdict,
    todayWorkout: Workout?,
    onStartWorkout: (Workout) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val shape = RoundedCornerShape(DaftThemeTokens.radii.pill)
    val accent = when (verdict.state.lowercase()) {
        "hard", "ready", "fresh", "go" -> colors.good
        "easy", "rest", "recover" -> colors.warn
        "tired", "fatigued" -> colors.danger
        else -> colors.accent
    }
    DaftCard(accentStripeColor = accent) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = daftString(
                            "kmp.feed.readiness",
                            mapOf(
                                "state" to when (verdict.state) {
                                    "ready" -> daftString("kmp.feed.ready")
                                    "easy" -> daftString("kmp.feed.easy")
                                    "take-care" -> daftString("kmp.feed.takeCare")
                                    else -> verdict.state.replaceFirstChar { it.uppercase() }
                                },
                            ),
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.ink,
                    )
                    Box(
                        modifier = Modifier
                            .background(colors.surface2, shape)
                            .border(1.dp, colors.line, shape)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = verdict.basis.uppercase(),
                            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                            color = colors.muted,
                        )
                    }
                }
                val advice = verdict.reasons.firstOrNull().orEmpty()
                if (advice.isNotBlank()) {
                    Text(
                        text = advice,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (todayWorkout != null) {
                Spacer(Modifier.width(spacing.s2))
                Button(
                    onClick = { onStartWorkout(todayWorkout) },
                    shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accentFill,
                        contentColor = colors.onAccentFill,
                    ),
                ) {
                    Icon(DaftIcons.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(todayWorkout.meta.name.take(12), maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun FeedRideCard(
    item: FeedRideItem,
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
        accentStripeColor = if (item.isHidden) colors.muted else if (isRun) colors.good else colors.accent,
        modifier = Modifier.clickable(onClick = onOpen),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.s2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (isRun) DaftIcons.DirectionsRun else DaftIcons.DirectionsBike,
                contentDescription = s.sport,
                tint = if (item.isHidden) colors.muted else colors.ink,
                modifier = Modifier.size(20.dp),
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
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                        color = colors.muted,
                    )
                    Box(
                        modifier = Modifier
                            .background(colors.surface2, shape)
                            .border(1.dp, colors.line, shape)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = item.loadSource.uppercase(),
                            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                            color = colors.muted,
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
                    modifier = Modifier.width(120.dp).height(44.dp),
                )
            }
        }

        if (compact && item.preview != null) {
            Spacer(Modifier.height(spacing.s2))
            RidePreviewThumbnail(
                preview = item.preview,
                modifier = Modifier.fillMaxWidth().height(48.dp),
            )
        }

        Spacer(Modifier.height(spacing.s2))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.s3)) {
                MetricChip(daftString("kmp.feed.time"), TrainingConverters.formatDuration(s.duration.roundToInt()))
                MetricChip("TSS", item.effectiveTss.roundToInt().toString())
                s.distance?.takeIf { it > 0.0 }?.let { d ->
                    MetricChip(daftString("kmp.feed.dist"), "${TrainingConverters.formatOneDec(d / 1000.0)} km")
                }
                s.kj?.takeIf { it > 0.0 }?.let { kj ->
                    MetricChip(daftString("kmp.feed.work"), "${kj.roundToInt()} kJ")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = daftString(if (item.isHidden) "kmp.feed.unhide" else "kmp.feed.hide"),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.muted,
                    modifier = Modifier.clickable(onClick = onToggleHide).padding(4.dp),
                )
                Text(
                    text = daftString("common.delete"),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.danger,
                    modifier = Modifier.clickable(onClick = onDelete).padding(4.dp),
                )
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
            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
            color = colors.muted,
        )
        Text(
            text = value,
            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
            color = colors.ink,
        )
    }
}

@Composable
private fun RidePreviewThumbnail(
    preview: RidePreview.RidePreviewData,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
    Canvas(
        modifier = modifier
            .clip(shape)
            .background(colors.recessed)
            .border(1.dp, colors.line, shape),
    ) {
        val pad = 4f
        val drawW = (size.width - pad * 2f).coerceAtLeast(1f)
        val drawH = (size.height - pad * 2f).coerceAtLeast(1f)
        if (preview.track.size >= 2) {
            val minLat = preview.track.minOf { it.first }
            val maxLat = preview.track.maxOf { it.first }
            val minLon = preview.track.minOf { it.second }
            val maxLon = preview.track.maxOf { it.second }
            val spanLat = (maxLat - minLat).coerceAtLeast(1e-6)
            val spanLon = (maxLon - minLon).coerceAtLeast(1e-6)
            val path = Path()
            preview.track.forEachIndexed { idx, (lat, lon) ->
                val x = pad + ((lon - minLon) / spanLon).toFloat() * drawW
                val y = pad + (1f - ((lat - minLat) / spanLat).toFloat()) * drawH
                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color = colors.accent, style = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        } else {
            val pts = preview.power.filterNotNull()
            if (pts.size >= 2) {
                val maxP = (pts.maxOrNull() ?: 1).coerceAtLeast(1).toFloat()
                val step = drawW / (preview.power.size - 1).coerceAtLeast(1).toFloat()
                val path = Path()
                var started = false
                preview.power.forEachIndexed { idx, w ->
                    if (w != null) {
                        val x = pad + idx * step
                        val y = pad + (1f - (w / maxP).coerceIn(0f, 1f)) * drawH
                        if (!started) {
                            path.moveTo(x, y)
                            started = true
                        } else {
                            path.lineTo(x, y)
                        }
                    }
                }
                if (started) {
                    drawPath(path, color = colors.accent, style = Stroke(width = 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            } else {
                drawLine(colors.line, Offset(pad, size.height / 2f), Offset(size.width - pad, size.height / 2f), 1f)
            }
        }
    }
}
