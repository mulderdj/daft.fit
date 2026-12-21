package fit.daft.feature.training.progress

import fit.daft.ui.designsystem.i18n.daftString
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fit.daft.feature.training.TrainingConverters
import fit.daft.ui.charts.PmcAndHealthCharts
import fit.daft.ui.charts.PowerDurationChart
import fit.daft.ui.charts.rememberChartCursorState
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftMetricTile
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftSegmentedControl
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.DaftZoneBadge
import kotlin.math.roundToInt

/**
 * Adaptive Progress screen featuring synchronized PMC & Health charts,
 * cycling-only Power Duration / CP model card with offer banner, 7-zone breakdown,
 * threshold history, and Running Progress / PBs.
 */
@Composable
fun ProgressScreen(
    state: ProgressUiState,
    windowSizeClass: DaftWindowSizeClass,
    onIntent: (ProgressIntent) -> Unit,
    /** Slot before the page title: the app shell puts the photo pill (opens You) here. */
    headerLeading: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val zones = DaftThemeTokens.zones
    val spacing = DaftThemeTokens.spacing
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val sharedCursor = rememberChartCursorState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
            .padding(spacing.s3),
        verticalArrangement = Arrangement.spacedBy(spacing.s2),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                headerLeading?.invoke()
                Text(
                    text = daftString("nav.progress"),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.ink,
                )
            }
            OutlinedButton(
                onClick = { onIntent(ProgressIntent.OpenWellnessDialog) },
                shape = shape,
                border = BorderStroke(1.dp, colors.borderControl),
            ) {
                Text(daftString("kmp.training.logWellness"), color = colors.ink)
            }
        }

        // Capacitor layout: a topic switch under the header picks which cards show.
        var topic by rememberSaveable { mutableStateOf(ProgressTopic.ALL) }
        val topicLabels = ProgressTopic.entries.associateWith { daftString(it.key) }
        DaftSegmentedControl(
            options = ProgressTopic.entries,
            selected = topic,
            onSelect = { topic = it },
            labelOf = { topicLabels.getValue(it) },
            modifier = Modifier.fillMaxWidth(),
        )
        val showLoad = topic == ProgressTopic.ALL || topic == ProgressTopic.LOAD || topic == ProgressTopic.HEALTH
        val showCycling = topic == ProgressTopic.ALL || topic == ProgressTopic.CYCLING
        val showRunning = topic == ProgressTopic.ALL || topic == ProgressTopic.RUNNING

        val banner = state.statusMessage ?: state.errorMessage
        if (banner != null) {
            val isErr = state.errorMessage != null
            DaftCard(accentStripeColor = if (isErr) colors.danger else colors.accent) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(banner, style = MaterialTheme.typography.bodySmall, color = if (isErr) colors.danger else colors.ink, modifier = Modifier.weight(1f))
                    Text(
                        text = daftString("kmp.common.dismiss"),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.accent,
                        modifier = Modifier.clickable { onIntent(ProgressIntent.DismissMessage) }.padding(4.dp),
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(spacing.s3),
        ) {
            // 1. Form & Health (Synchronized)
            if (showLoad) item("form-health") {
                DaftCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(daftString("kmp.training.formHealth"), style = MaterialTheme.typography.titleMedium, color = colors.ink)
                        val rangeLabels = mapOf(
                            ProgressRange.D42 to daftString("kmp.range.d42"),
                            ProgressRange.D90 to daftString("kmp.range.d90"),
                            ProgressRange.D180 to daftString("kmp.range.d180"),
                            ProgressRange.Y1 to daftString("kmp.range.y1"),
                            ProgressRange.ALL to daftString("common.all"),
                        )
                        DaftChipSelect(
                            options = ProgressRange.entries,
                            selected = state.range,
                            onSelect = { onIntent(ProgressIntent.SetRange(it)) },
                            labelOf = { rangeLabels.getValue(it) },
                            contentDescription = daftString("kmp.training.range"),
                        )
                    }
                    Spacer(Modifier.height(spacing.s2))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                    ) {
                        DaftMetricTile("CTL", TrainingConverters.formatOneDec(state.currentCtl), modifier = Modifier.weight(1f), accentColor = colors.accent)
                        DaftMetricTile("ATL", TrainingConverters.formatOneDec(state.currentAtl), modifier = Modifier.weight(1f), accentColor = colors.hr)
                        DaftMetricTile(
                            "TSB",
                            TrainingConverters.formatOneDec(state.currentTsb),
                            subtext = state.formLabel.ifBlank { null },
                            modifier = Modifier.weight(1f),
                            accentColor = if (state.currentTsb >= 0) colors.good else colors.warn,
                        )
                    }
                    Spacer(Modifier.height(spacing.s3))
                    PmcAndHealthCharts(
                        pmcPoints = state.pmcPoints,
                        healthPoints = state.healthPoints,
                        cursorState = sharedCursor,
                    )
                }
            }

            // 2. Power & Rider Model (Cycling Only)
            if (showCycling) item("power-model") {
                DaftCard {
                    DaftSectionHeader(title = daftString("kmp.training.powerRiderModelCycling"))
                    if (state.showCpOffer) {
                        val fit = state.riderModel?.fitted
                        if (fit != null && fit.cp != null && fit.wprime != null) {
                            Spacer(Modifier.height(spacing.s1))
                            DaftCard(accentStripeColor = colors.good) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = daftString("kmp.progress.newCp", mapOf("cp" to "${fit.cp}", "kj" to TrainingConverters.formatOneDec(fit.wprime!! / 1000.0))),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = colors.ink,
                                        )
                                        Text(daftString("kmp.training.basedOn90Day"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        OutlinedButton(
                                            onClick = { onIntent(ProgressIntent.DismissCpOffer) },
                                            shape = shape,
                                            border = BorderStroke(1.dp, colors.borderControl),
                                        ) { Text(daftString("kmp.common.dismiss"), color = colors.ink) }
                                        Button(
                                            onClick = { onIntent(ProgressIntent.AcceptCpOffer) },
                                            shape = shape,
                                            colors = ButtonDefaults.buttonColors(containerColor = colors.goodFill, contentColor = colors.onAccentFill),
                                        ) { Text(daftString("rider.accept")) }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(spacing.s2))
                    PowerDurationChart(
                        rideCurve = emptyList(),
                        curve90Day = state.curve90Day,
                        allTimeCurve = state.allTimeCurve,
                        cpModel = state.cpModelOverlay,
                        modifier = Modifier.fillMaxWidth().height(190.dp),
                    )

                    Spacer(Modifier.height(spacing.s3))
                    DaftSectionHeader(title = daftString("kmp.training.timeInZone"))
                    val totalZoneSec = state.zoneSeconds.sum().coerceAtLeast(1.0)
                    for (z in 0 until 7) {
                        val sec = state.zoneSeconds.getOrElse(z) { 0.0 }
                        val frac = (sec / totalZoneSec).toFloat().coerceIn(0f, 1f)
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                        ) {
                            DaftZoneBadge(zone = z + 1)
                            Box(modifier = Modifier.weight(1f).height(8.dp).background(colors.surface2, RoundedCornerShape(2.dp))) {
                                Box(modifier = Modifier.fillMaxWidth(frac).height(8.dp).background(zones.fillColor(z + 1), RoundedCornerShape(2.dp)))
                            }
                            Text(
                                text = TrainingConverters.formatDuration(sec.roundToInt()),
                                style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                                color = colors.muted,
                                modifier = Modifier.width(64.dp),
                            )
                        }
                    }

                    if (state.thresholdEntries.isNotEmpty()) {
                        Spacer(Modifier.height(spacing.s3))
                        DaftSectionHeader(title = daftString("kmp.training.thresholdHistory"))
                        for (entry in state.thresholdEntries.takeLast(6).reversed()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(entry.day, style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.muted)
                                Text(
                                    text = buildString {
                                        entry.ftp?.let { append("FTP $it W ") }
                                        entry.runningPace?.let { append("Pace ${TrainingConverters.formatPace(it)}") }
                                    }.trim().ifEmpty { "--" },
                                    style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                                    color = colors.ink,
                                )
                            }
                        }
                    }
                }
            }

            // 3. Running Progress & Personal Bests
            if (showRunning) item("running-progress") {
                DaftCard {
                    DaftSectionHeader(title = daftString("kmp.training.runningProgress"))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                    ) {
                        DaftMetricTile(
                            label = daftString("term.thresholdPace.title"),
                            value = TrainingConverters.formatPace(state.runningThresholdPaceSec),
                            modifier = Modifier.weight(1f),
                        )
                        DaftMetricTile(
                            label = daftString("term.vdot.title"),
                            value = state.runningVdot?.let { TrainingConverters.formatOneDec(it) } ?: "--",
                            modifier = Modifier.weight(1f),
                        )
                    }
                    val pbs = state.runningPbs
                    if (pbs != null && pbs.any) {
                        Spacer(Modifier.height(spacing.s2))
                        DaftSectionHeader(title = daftString("pb.title"))
                        for (k in pbs.keys) {
                            val ever = k.ever ?: continue
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(distanceLabel(k.key), style = MaterialTheme.typography.bodySmall, color = colors.ink)
                                Text(
                                    text = "${TrainingConverters.formatDuration(ever.value.roundToInt())} · ${ever.day}",
                                    style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                                    color = colors.muted,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (state.showWellnessDialog) {
        ManualWellnessDialog(
            defaultDay = state.today,
            onSave = { onIntent(ProgressIntent.SaveManualWellness(it)) },
            onDismiss = { onIntent(ProgressIntent.CloseWellnessDialog) },
        )
    }
}

private fun distanceLabel(meters: Int): String = when (meters) {
    1000 -> "1 km"
    1609 -> "1 mi"
    5000 -> "5 km"
    10_000 -> "10 km"
    21_097 -> "Half Marathon"
    42_195 -> "Marathon"
    else -> "${meters} m"
}

/** Progress topics, in the Capacitor order. */
private enum class ProgressTopic(val key: String) {
    ALL("training.topicAll"),
    CYCLING("training.topicCycling"),
    RUNNING("training.topicRunning"),
    LOAD("training.topicLoad"),
    HEALTH("training.topicHealth"),
}
